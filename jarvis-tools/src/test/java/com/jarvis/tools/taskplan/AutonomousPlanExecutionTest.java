package com.jarvis.tools.taskplan;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.common.ai.*;
import com.jarvis.common.auth.CurrentUserContext;
import com.jarvis.common.companion.InMemoryCompanionStore;
import com.jarvis.common.companion.TaskExecutionContext;
import com.jarvis.common.event.CognitiveEventBus;
import com.jarvis.common.knowledge.KnowledgeMode;
import com.jarvis.tools.*;
import com.jarvis.tools.dataset.StoreAuditDatasetService;
import com.jarvis.tools.runtime.*;
import com.jarvis.tools.schema.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AutonomousPlanExecutionTest {
    @Test
    void companionMakesItsOwnPlanAndUsesDistinctRealResultsToCompleteItsSteps() {
        var mapper = new ObjectMapper();
        var plans = new DynamicPlanService(new InMemoryCompanionStore(), mapper);
        plans.register("owner", "task", "RUNNING");
        var planTool = new DynamicPlanTool(plans);
        var fixture = new ReadFixture();
        var manager = new DefaultToolManager(List.of(planTool, fixture));
        ReflectionTestUtils.setField(manager, "companionPlans", plans);
        var bus = mock(CognitiveEventBus.class);
        var provider = mock(AIProvider.class);
        when(provider.provider()).thenReturn("scripted");
        var turn = new AtomicInteger();
        when(provider.toolChat(any(), anyList(), anyList(), eq(AIJobType.MAIN_MODEL))).thenAnswer(invocation -> {
            List<ModelMessage> messages = invocation.getArgument(1);
            List<NativeToolDefinition> tools = invocation.getArgument(2);
            int next = turn.incrementAndGet();
            return switch (next) {
                case 1 -> {
                    assertThat(messages).anyMatch(m -> m.role().equals("system") && m.content().contains("Use taskplan tools"));
                    assertThat(tools).extracting(NativeToolDefinition::name).contains("taskplan__create", "fixture__read");
                    yield call(next, "taskplan__create", Map.of(
                            "title", "Porównaj oba dokumenty", "steps", List.of("Odczytaj A", "Odczytaj B")));
                }
                case 2 -> transition(next, plans, 0, "IN_PROGRESS", null);
                case 3 -> call(next, "fixture__read", Map.of("name", "a"));
                case 4 -> transition(next, plans, 0, "COMPLETED", receipt(messages, "wartość A: 31"));
                case 5 -> transition(next, plans, 1, "IN_PROGRESS", null);
                case 6 -> call(next, "fixture__read", Map.of("name", "b"));
                case 7 -> transition(next, plans, 1, "COMPLETED", receipt(messages, "wartość B: 12"));
                case 8 -> call(next, "taskplan__complete", Map.of("expectedRevision", plan(plans).revision()));
                case 9 -> new ModelResponse("A: 31, B: 12. Różnica: 19.", "", List.of(), "stop", new ModelUsage(0, 0, 0));
                default -> throw new AssertionError("Unexpected extra model round: " + next);
            };
        });
        var loop = new NativeToolLoopService(List.of(provider), manager, query -> ToolIntent.NO_TOOL,
                new ToolRuntimeProperties(true, 3, 3, 1, 0, "native", 5, 20, 2, 3, 30),
                bus, new ToolRuntimeDebugService(), mapper,
                new NativeToolSchemaMapper(new DefaultToolRegistry(List.of(planTool, fixture))),
                new StoreAuditDatasetService(bus));
        loop.setTaskPlanService(new com.jarvis.tools.planner.TaskPlanService(mapper, ""));
        var result = new AtomicReference<ToolCallingResult>();
        CurrentUserContext.runAs("owner", () -> TaskExecutionContext.run("task", () ->
                result.set(loop.execute(new ToolCallingRequest("request", "conversation",
                        "Porównaj dokumenty A i B i podaj różnicę.", "Compare both documents", "", "Base",
                        new Brain(BrainType.FAST, "scripted", "fixture", "scripted", "", 0L, ReasoningLevel.LOW),
                        KnowledgeMode.FAST)))));

        assertThat(turn).hasValue(9);
        assertThat(fixture.reads).containsExactly("a", "b");
        assertThat(result.get().finalAnswer()).isEqualTo("A: 31, B: 12. Różnica: 19.");
        assertThat(result.get().terminationInfo().completed()).isTrue();
        assertThat(plan(plans).status()).isEqualTo("COMPLETED");
        assertThat(plan(plans).steps()).extracting(DynamicPlan.Step::status).containsExactly("COMPLETED", "COMPLETED");
        assertThat(plan(plans).steps()).extracting(DynamicPlan.Step::evidenceRef).doesNotContainNull().doesNotHaveDuplicates();
        assertThat(plans.revisions("owner", "task")).extracting(DynamicPlan::completedStepCount)
                .containsExactly(0, 0, 1, 1, 2, 2);
    }

    private static DynamicPlan plan(DynamicPlanService service) {
        return service.find("owner", "task").orElseThrow();
    }

    private static ModelResponse transition(int call, DynamicPlanService plans, int step, String status, String ref) {
        var p = plan(plans);
        var args = new java.util.LinkedHashMap<String, Object>();
        args.put("expectedRevision", p.revision());
        args.put("stepId", p.steps().get(step).stepId());
        args.put("status", status);
        if (ref != null) args.put("evidenceRef", ref);
        return call(call, "taskplan__update_step", args);
    }

    private static String receipt(List<ModelMessage> messages, String expected) {
        String actual = messages.stream().filter(m -> m.role().equals("tool") && m.content().contains(expected))
                .map(ModelMessage::content).reduce((a, b) -> b).orElseThrow();
        var ref = Pattern.compile("\"executionEvidenceRef\"\\s*:\\s*\"([^\"]+)\"").matcher(actual);
        assertThat(ref.find()).as("real fixture receipt in tool response").isTrue();
        return ref.group(1);
    }

    private static ModelResponse call(int id, String tool, Map<String, Object> args) {
        return new ModelResponse("", "", List.of(new ModelToolCall("call-" + id, tool, args)),
                "tool_calls", new ModelUsage(0, 0, 0));
    }

    private static final class ReadFixture implements JarvisTool, ToolSchemaProvider {
        private final List<String> reads = new ArrayList<>();

        @Override public String getName() { return "fixture"; }
        @Override public String getDescription() { return "Read the fixture document"; }
        @Override public ToolDefinition definition() {
            return new ToolDefinition(getName(), getDescription(), List.of(new ToolOperationDefinition("READ",
                    getDescription(), List.of(new ToolArgumentDefinition("name", "string", true, "Document name")),
                    false, ToolSafetyLevel.READ)));
        }
        @Override public ToolResult execute(ToolRequest request) {
            String name = request.arguments().get("name").toString();
            reads.add(name);
            String evidence = switch (name) {
                case "a" -> "wartość A: 31";
                case "b" -> "wartość B: 12";
                default -> throw new IllegalArgumentException("Unexpected fixture " + name);
            };
            return new ToolResult(true, getName(), request.operation(), request.requestId(), request.conversationId(),
                    false, List.of(), "Read succeeded", Map.of("content", evidence), "", "", false, "");
        }
    }
}

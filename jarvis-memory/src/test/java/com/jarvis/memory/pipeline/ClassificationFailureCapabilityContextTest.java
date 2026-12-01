package com.jarvis.memory.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.common.ai.*;
import com.jarvis.common.auth.CurrentUserContext;
import com.jarvis.common.companion.AutonomousOrchestration;
import com.jarvis.common.dto.ChatRequest;
import com.jarvis.common.event.CognitiveEventBus;
import com.jarvis.common.model.ActiveModelService;
import com.jarvis.memory.conversation.ConversationTitleService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Production 555198e6: a failed router inference was answered as "calendar/weather/exchange unavailable". */
class ClassificationFailureCapabilityContextTest {
    static final class Peg extends AIProviderException implements GenerationProtocolFailure {
        Peg() { super("BACKEND_ERROR: {category=OUTPUT_PARSE_ERROR, message=peg-native}"); }
        public String category() { return "OUTPUT_PARSE_ERROR"; }
    }


    @Test
    void failedClassificationKeepsAuthoritativeCapabilitiesAndForbidsFabricatedRefusals() {
        var state = Map.<String, Object>of("capabilities", List.of(Map.of("family", "calendar", "operations", 3), Map.of("family", "weather", "operations", 1), Map.of("family", "exchange", "operations", 1)),
                "integrations", Map.of("calendar", "CONNECTED"));
        var orchestrator = new AutonomousOrchestration() {
            public Outcome orchestrate(String o, String c, String r, String m, Brain b) { throw new AssertionError(); }
            public Outcome orchestrate(String o, String c, String r, Context context, Brain b) {
                throw new IllegalStateException("Semantic decision exhausted bounded attempts", new AIProviderException("BACKEND_ERROR: {category=OUTPUT_PARSE_ERROR}"));
            }
            public Map<String, Object> conversationState(String owner, String conversation) { return state; }
        };
        var beans = new StaticListableBeanFactory();
        beans.addBean("orchestrator", orchestrator);
        var stage = new AutonomousOrchestrationStage(beans.getBeanProvider(AutonomousOrchestration.class), mock(ConversationTitleService.class));
        var brain = new Brain(BrainType.FAST, "fake", "m", "");
        var initial = PipelineContext.initial("c", "r", new ChatRequest("c", "podaj pogode na jutro w warszawie i sprawdź kalendarz"), e -> { }, e -> { })
                .withExecution(null, brain).withMetadata("conversationSystemPrompt", "You are J.A.R.V.I.S.");
        var holder = new java.util.concurrent.atomic.AtomicReference<PipelineContext>();
        CurrentUserContext.runAs("owner", () -> holder.set(stage.execute(initial)));
        var routed = holder.get();
        assertThat(routed.metadata()).containsEntry("semanticClassificationFailed", true).containsEntry("companionState", state);

        var seen = new ArrayList<List<ModelMessage>>();
        var provider = mock(AIProvider.class);
        when(provider.provider()).thenReturn("fake");
        when(provider.toolChat(any(), anyList(), anyList(), any())).thenAnswer(i -> {
            seen.add(List.copyOf(i.getArgument(1)));
            return new ModelResponse("Wystąpił wewnętrzny błąd przetwarzania. Spróbuj ponownie.", "", List.of(), "stop", new ModelUsage(1, 1, 2));
        });
        new ModelExecutionStage(List.of(provider), c -> "PROMPT", new MainModelActionParser(new ObjectMapper()), mock(CognitiveEventBus.class),
                mock(ActiveModelService.class), new AttachmentRetrievalIntentDetector()).execute(routed);
        String prompt = String.join("\n", seen.getFirst().stream().map(ModelMessage::content).toList());
        assertThat(prompt).contains("AUTHORITATIVE_COMPANION_OBSERVATION").contains("calendar").contains("NOT because any capability or integration is missing");

        // Screenshot 2026-12-01 01:27: the fallback reply hit the same engine error and the user saw
        // "Cognitive pipeline failed". It must degrade to an honest notice instead.
        var broken = mock(AIProvider.class);
        when(broken.provider()).thenReturn("fake");
        when(broken.toolChat(any(), anyList(), anyList(), any())).thenThrow(new Peg());
        var result = new ModelExecutionStage(List.of(broken), c -> "PROMPT", new MainModelActionParser(new ObjectMapper()), mock(CognitiveEventBus.class),
                mock(ActiveModelService.class), new AttachmentRetrievalIntentDetector()).execute(routed);
        assertThat(result.response()).contains("formacie").contains("integracjami").doesNotContainIgnoringCase("niedostępn");
        assertThat(result.metadata()).containsEntry("deterministicFailureNotice", true);
    }
}

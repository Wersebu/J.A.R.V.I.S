package com.jarvis.api.companion;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.common.ai.*;
import com.jarvis.common.companion.AutonomousOrchestration;
import com.jarvis.common.companion.InMemoryCompanionStore;
import com.jarvis.tools.runtime.NativeToolSchemaMapper;
import com.jarvis.tools.runtime.ToolIntent;
import com.jarvis.tools.schema.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Reproduces production request 555198e6 (llama.cpp, GPT-OSS 20B Vision V2, 2026-11-30 22:20):
 * every native orchestration__decide call failed inside llama-server with "The model produced output
 * that does not match the expected peg-native format"; the router retried the same mechanism three
 * times and the turn fell back to a conversation-only answer claiming the integrations were absent.
 */
class RoutingProtocolRecoveryTest {
    static final String REQUEST = "podaj pogode na jutro w warszawie kurs horwackiej kuny euro oraz funta brytyjskiego i sprawdź kalendarz";
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

    /** Typed like LlamaBackendError (engine module) without depending on it. */
    static final class ProtocolError extends AIProviderException implements GenerationProtocolFailure {
        private final String category;
        ProtocolError(String category, String message) { super("BACKEND_ERROR: {category=" + category + ", message=" + message + "}"); this.category = category; }
        @Override public String category() { return category; }
    }

    private final AIProvider provider = mock(AIProvider.class);
    private final CompanionTasks tasks = mock(CompanionTasks.class);
    private final Brain brain = new Brain(BrainType.FAST, "llamacpp", "gpt-oss-20b-vision-v2/gpt-oss-20b-VISION-v2-MXFP4.gguf", "");

    private SemanticOrchestrator engine() {
        when(provider.provider()).thenReturn("llamacpp");
        when(provider.supportsStreamingChat()).thenReturn(true);
        when(tasks.submitOrchestration(anyString(), anyString(), anyString(), anyString(), anyList(), anySet(), eq(false)))
                .thenReturn(new CompanionTasks.Task("root", "CONVERSATION", "RUNNING", 50, null, java.time.Instant.now(), java.time.Instant.now(), null, null));
        var schemas = mock(NativeToolSchemaMapper.class);
        when(schemas.definitions(ToolIntent.NO_TOOL)).thenReturn(List.of());
        var registry = mock(ToolRegistry.class);
        when(registry.definitions()).thenReturn(List.of(
                family("weather", "Weather forecasts for a place and date", "forecast"),
                family("exchange", "Published currency exchange rates (NBP)", "rate"),
                family("calendar", "The user's connected Google Calendar", "list_events"),
                family("web", "Public web search", "search_web")));
        var engine = new SemanticOrchestrator(List.of(provider), schemas, registry, tasks, new InMemoryCompanionStore(), mapper, true);
        // Production declared VISION/TOOLS/REASONING only, so routing starts with the native tool call.
        var inference = mock(InferenceControl.class);
        when(inference.selection()).thenReturn(new InferenceControl.Selection("e05258f9-4ba7-4594-9e24-1dd768cbb8fd", "llamacpp", brain.model(),
                Map.of("declaredCapabilities", List.of("VISION", "TOOLS", "REASONING"))));
        ReflectionTestUtils.setField(engine, "inference", inference);
        return engine;
    }

    private static ToolDefinition family(String name, String description, String operation) {
        return new ToolDefinition(name, description, List.of(new ToolOperationDefinition(operation, description, List.of(), false, ToolSafetyLevel.READ)));
    }

    private String decision() throws Exception {
        var units = List.of(
                Map.of("subject", "forecast", "name", "Pogoda jutro w Warszawie", "goal", "Prognoza pogody na jutro dla Warszawy", "families", List.of("weather"), "requiresResearch", false, "sources", "PUBLIC", "entities", List.of("Warszawa")),
                Map.of("subject", "currency-rates", "name", "Kursy walut", "goal", "Kursy HRK (kuna chorwacka), EUR i GBP do PLN; kuna została wycofana, ustal to na podstawie źródła", "families", List.of("exchange"), "requiresResearch", false, "sources", "PUBLIC", "entities", List.of("HRK", "EUR", "GBP")),
                Map.of("subject", "calendar", "name", "Kalendarz", "goal", "Sprawdź wydarzenia w kalendarzu użytkownika", "families", List.of("calendar"), "requiresResearch", false, "sources", "PRIVATE", "entities", List.of()));
        return mapper.writeValueAsString(Map.of("currentIntent", "Pogoda na jutro w Warszawie, kursy HRK, EUR i GBP oraz sprawdzenie kalendarza", "relation", "NEW",
                "action", "DELEGATE", "answer", "", "families", List.of("weather", "exchange", "calendar"), "operations", List.of(), "deliverables", units));
    }

    private static ModelResponse text(String content) { return new ModelResponse(content, "", List.of(), "stop", new ModelUsage(5095, 300, 5395)); }

    @Test
    void pegNativeFailureSwitchesProtocolInsteadOfRepeatingItAndRoutesAllThreeDeliverables() throws Exception {
        var engine = engine();
        var nativeCalls = new AtomicInteger();
        var schemaCalls = new AtomicInteger();
        var plainCalls = new AtomicInteger();
        when(provider.toolChat(any(), anyList(), anyList(), any())).thenAnswer(i -> {
            List<ModelMessage> sent = i.getArgument(1);
            if (nativeCalls.incrementAndGet() == 2)
                assertTrue(sent.stream().anyMatch(m -> m.content().startsWith("Your previous response was rejected by the inference server") && m.content().contains("orchestration__decide")),
                        "the retry must tell the model what was wrong and how to call the tool");
            throw new ProtocolError("OUTPUT_PARSE_ERROR", "The model produced output that does not match the expected peg-native format");
        });
        String decision = decision();
        when(provider.streamChat(any(), anyList(), anyList(), anyMap(), any(), any())).thenAnswer(i -> {
            Map<?, ?> schema = i.getArgument(3);
            List<ModelMessage> messages = i.getArgument(1);
            if (!schema.isEmpty()) { schemaCalls.incrementAndGet(); throw new ProtocolError("SCHEMA_ERROR", "grammar not supported with reasoning"); }
            plainCalls.incrementAndGet();
            assertTrue(messages.getFirst().content().contains("routing-text"), "plain mode must carry its own contract in the leading system message");
            assertTrue(messages.stream().noneMatch(m -> m.content().startsWith("Repair rejected decision")), "protocol failures are not content repairs");
            return text("```json\n" + decision + "\n```");
        });

        var outcome = engine.orchestrate("owner", "conversation", "555198e6-01d3-431d-8690-5755a131b3a8", AutonomousOrchestration.Context.current(REQUEST), brain);

        assertEquals("DELEGATE", outcome.action());
        assertEquals(2, nativeCalls.get(), "one corrective retry with feedback, then the mode is abandoned");
        assertEquals(2, schemaCalls.get());
        assertEquals(1, plainCalls.get());
        @SuppressWarnings("unchecked") var agents = (org.mockito.ArgumentCaptor<List<AutonomousOrchestration.Agent>>) (Object) org.mockito.ArgumentCaptor.forClass(List.class);
        verify(tasks).submitOrchestration(anyString(), anyString(), anyString(), anyString(), agents.capture(), anySet(), eq(false));
        var planned = agents.getValue();
        assertEquals(3, planned.size());
        assertTrue(planned.stream().anyMatch(a -> a.tools().contains("weather__forecast")));
        assertTrue(planned.stream().anyMatch(a -> a.tools().contains("calendar__list_events")));
        var rates = planned.stream().filter(a -> a.tools().contains("exchange__rate")).findFirst().orElseThrow();
        assertEquals(List.of("HRK", "EUR", "GBP"), rates.contract().get("entities"), "HRK is preserved, never replaced by another currency");

        // Negotiated per configuration: the next request starts with the working mode.
        engine.orchestrate("owner", "conversation", "next-request", AutonomousOrchestration.Context.current(REQUEST), brain);
        assertEquals(2, nativeCalls.get());
        assertEquals(2, schemaCalls.get());
        assertEquals(2, plainCalls.get());
    }

    @Test
    void exhaustedProtocolsFailHonestlyWithoutConsumingContentRepairs() {
        var engine = engine();
        when(provider.toolChat(any(), anyList(), anyList(), any())).thenThrow(new ProtocolError("OUTPUT_PARSE_ERROR", "peg-native"));
        when(provider.streamChat(any(), anyList(), anyList(), anyMap(), any(), any())).thenThrow(new ProtocolError("OUTPUT_PARSE_ERROR", "peg-native"));
        var failure = assertThrows(IllegalStateException.class, () -> engine.orchestrate("owner", "c", "r", AutonomousOrchestration.Context.current(REQUEST), brain));
        assertTrue(GenerationProtocolFailure.of(failure).isPresent(), "the typed cause is preserved for diagnostics");
        verify(provider, times(2)).toolChat(any(), anyList(), anyList(), any());
        verify(provider, times(4)).streamChat(any(), anyList(), anyList(), anyMap(), any(), any());
        verify(tasks, never()).submitOrchestration(anyString(), anyString(), anyString(), anyString(), anyList(), anySet(), anyBoolean());
    }

    @Test
    void malformedPlainDecisionStillGoesThroughContentRepairAndFullValidation() throws Exception {
        var engine = engine();
        when(provider.toolChat(any(), anyList(), anyList(), any())).thenThrow(new ProtocolError("OUTPUT_PARSE_ERROR", "peg-native"));
        String decision = decision();
        var plain = new AtomicInteger();
        when(provider.streamChat(any(), anyList(), anyList(), anyMap(), any(), any())).thenAnswer(i -> {
            Map<?, ?> schema = i.getArgument(3);
            if (!schema.isEmpty()) throw new ProtocolError("SCHEMA_ERROR", "grammar");
            return plain.incrementAndGet() == 1 ? text("{\"action\":\"DELEGATE\",\"families\":[\"unknown_family\"]") : text(decision);
        });
        assertEquals("DELEGATE", engine.orchestrate("owner", "c", "r2", AutonomousOrchestration.Context.current(REQUEST), brain).action());
        assertEquals(2, plain.get(), "a truncated/invalid decision is never completed by Core; it is repaired by the model and revalidated");
    }
}

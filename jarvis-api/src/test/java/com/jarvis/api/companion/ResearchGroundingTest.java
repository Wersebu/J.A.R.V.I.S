package com.jarvis.api.companion;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.api.service.ChatService;
import com.jarvis.common.ai.*;
import com.jarvis.common.companion.*;
import com.jarvis.common.dto.ChatResponse;
import com.jarvis.tools.ToolRequest;
import com.jarvis.tools.ToolResult;
import com.jarvis.tools.runtime.*;
import com.jarvis.tools.schema.*;
import com.jarvis.tools.taskplan.DynamicPlanService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Regression coverage for the production incident where a public technical question was routed to
 * the private knowledge base only, an unrelated fabricated worker answer was accepted as success,
 * and short contextual follow-ups lost the research objective. No subject-specific facts are
 * hardcoded in production code; the entities here are only test data.
 */
class ResearchGroundingTest {
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private static final Map<String, Object> AUDI = Map.of(
            "objective", "Find the technical specifications of the 6.0 W12 engine used in the Audi A8 D3",
            "resolvedIntent", "Search the internet for the Audi A8 D3 6.0 W12 engine specifications",
            "relation", "CORRECTION", "userMessage", "sieci*", "subject", "audi-a8-d3-w12",
            "entities", List.of("Audi A8 D3", "6.0 W12"), "sources", "PUBLIC", "requiresResearch", true);
    private static final Set<String> RESEARCH_TOOLS = Set.of("knowledge__search_content", "web__search_web", "web__read_web_page");

    // ---------------------------------------------------------------- deliverable validation

    @Test void unrelatedEntityIsRejectedEvenWhenItClaimsReliableSources() {
        var rows = List.of(search("W12 Mercedes", "https://example.org/mercedes", "Mercedes-Benz W12 limousine", "Mercedes V12 engine"));
        var result = DeliverableValidator.validate(AUDI, RESEARCH_TOOLS,
                "Silnik Mercedes-Benz W12 V12 ma 6,0 l i 394 KM. Informacje pochodzą z wiarygodnych źródeł.", rows);
        assertEquals(DeliverableValidator.Status.ENTITY_MISMATCH, result.status());
        assertFalse(result.acceptable());
    }

    @Test void emptyInternalSearchIsNotSuccessfulPublicResearch() {
        var rows = List.of(row(Map.of("kind", "INTERNAL", "tool", "knowledge", "operation", "SEARCH_CONTENT", "success", true, "resultCount", 0)));
        var result = DeliverableValidator.validate(AUDI, RESEARCH_TOOLS,
                "Audi A8 D3 6.0 W12: nie znaleziono informacji w bazie wiedzy.", rows);
        assertEquals(DeliverableValidator.Status.INSUFFICIENT_EVIDENCE, result.status());
        assertTrue(result.guidance().contains("refine"));
    }

    @Test void unsupportedSourceAttributionIsRejected() {
        var rows = List.of(page("https://example.org/a8-w12", "Audi A8 D3 6.0 W12", "The Audi A8 D3 6.0 W12 engine ..."));
        var result = DeliverableValidator.validate(AUDI, RESEARCH_TOOLS,
                "Audi A8 D3 6.0 W12 ... Źródło: https://en.wikipedia.org/wiki/Volkswagen_W12", rows);
        assertEquals(DeliverableValidator.Status.UNSUPPORTED_SOURCE, result.status());
    }

    @Test void retrievedSourcesAboutAnotherEntityAreInsufficient() {
        var rows = List.of(page("https://example.org/bentley", "Bentley Continental W12", "Bentley engine page"));
        var result = DeliverableValidator.validate(AUDI, RESEARCH_TOOLS, "Audi A8 D3 6.0 W12 has ...", rows);
        assertEquals(DeliverableValidator.Status.INSUFFICIENT_EVIDENCE, result.status());
    }

    @Test void snippetOnlyEvidenceIsUnverifiedAndPageReadingValidates() {
        var snippet = List.of(search("Audi A8 D3 W12", "https://example.org/a8", "Audi A8 D3 6.0 W12", "6.0 W12 in the A8 D3"));
        var unverified = DeliverableValidator.validate(AUDI, RESEARCH_TOOLS, "Audi A8 D3 6,0 W12 ...", snippet);
        assertEquals(DeliverableValidator.Status.UNVERIFIED, unverified.status());
        assertTrue(unverified.acceptable());
        var read = new ArrayList<>(snippet);
        read.add(page("https://example.org/a8", "Audi A8 D3 6.0 W12", "Audi A8 D3 6.0 W12 technical data"));
        var validated = DeliverableValidator.validate(AUDI, RESEARCH_TOOLS, "Audi A8 D3 6.0 W12 ... [Źródło](https://example.org/a8)", read);
        assertEquals(DeliverableValidator.Status.VALIDATED, validated.status());
    }

    @Test void privateDeliverablesKeepTheirExistingCompletionSemantics() {
        var result = DeliverableValidator.validate(Map.of("sources", "PRIVATE", "entities", List.of("Inbox")), Set.of("gmail__search"), "3 messages", List.of());
        assertEquals(DeliverableValidator.Status.NOT_APPLICABLE, result.status());
    }

    // ---------------------------------------------------------------- routing / source selection

    @Test void dedicatedPublicDataApiIsAuthoritativeEvidence() {
        var weather = Map.<String, Object>of("sources", "PUBLIC", "entities", List.of(), "requiresResearch", false);
        var rows = List.of(row(Map.of("kind", "OTHER", "tool", "weather", "operation", "GET", "success", true, "source", "weather")));
        assertEquals(DeliverableValidator.Status.VALIDATED, DeliverableValidator.validate(weather, Set.of("weather__get", "web__search_web"), "Jutro 12 C.", rows).status());
        assertFalse(DeliverableValidator.research(weather), "a plain lookup does not receive the research protocol");
        assertTrue(DeliverableValidator.research(AUDI));
    }

    @Test void sourcesReportedByDedicatedApisMayBeCitedAndLookupsStayOnTheirApi() {
        // Production 2026-12-01 02:08: weather GET succeeded, the answer cited Open-Meteo, the agent was marked FAILED.
        var weather = Map.<String, Object>of("sources", "PUBLIC", "entities", List.of("Warszawa"), "requiresResearch", false);
        var rows = List.of(row(Map.of("kind", "OTHER", "tool", "weather", "operation", "GET", "success", true,
                "urls", List.of("https://api.open-meteo.com/v1/forecast?latitude=52.2&longitude=21.0", "https://open-meteo.com/en/docs"))));
        var tools = Set.of("weather__get", "web__search_web", "web__read_web_page");
        assertEquals(DeliverableValidator.Status.VALIDATED, DeliverableValidator.validate(weather, tools,
                "Jutro w Warszawie 3 °C, zachmurzenie. Źródło: [Open-Meteo](https://open-meteo.com)", rows).status());
        assertEquals(DeliverableValidator.Status.UNSUPPORTED_SOURCE, DeliverableValidator.validate(weather, tools,
                "Jutro w Warszawie 3 °C. Źródło: https://pogoda.example.org", rows).status(), "an unretrieved site is still rejected");
        // Simple lookups get no research protocol and are told to use their dedicated data operation first.
        var rates = Map.<String, Object>of("objective", "Kursy HRK, EUR i GBP", "sources", "PUBLIC", "entities", List.of("HRK", "EUR", "GBP"), "requiresResearch", false, "relation", "NEW");
        assertFalse(DeliverableValidator.research(rates));
        assertEquals("Kursy HRK, EUR i GBP", SemanticOrchestrator.workerObjective(rates, Set.of("exchange__rate", "web__search_web", "web__read_web_page")),
                "plain lookups keep a lean goal; the dedicated-API preference is a single tool-loop line");
    }

    @Test void publicFactDeliverableReceivesWebFallbackAndStructuredObjective() throws Exception {
        var fixture = router();
        var route = route("CORRECTION", "Search the internet for the Audi A8 D3 6.0 W12 engine specifications",
                deliverable(List.of("knowledge"), "PUBLIC", List.of("Audi A8 D3", "6.0 W12")));
        when(fixture.provider.toolChat(any(), anyList(), anyList(), any())).thenReturn(response(mapper.writeValueAsString(route)));
        var outcome = fixture.engine.orchestrate("owner", "c", "r1", new AutonomousOrchestration.Context("sieci*", List.of(new AutonomousOrchestration.Reference("conversation", "USER", "q1", "a to samo pytanie tylko dodam ze chodzi mi o audi a8 d3? (silnik 6.0 w12)"), new AutonomousOrchestration.Reference("conversation", "USER", "q2", "sprawdź w sioeci")), List.of(), List.of(), List.of()), brain());
        assertEquals("DELEGATE", outcome.action());
        assertEquals("Search the internet for the Audi A8 D3 6.0 W12 engine specifications", outcome.resolvedIntent());
        var agents = captureAgents(fixture);
        var agent = agents.getFirst();
        assertTrue(agent.tools().containsAll(List.of("web__search_web", "web__read_web_page", "knowledge__search_content")), agent.tools().toString());
        assertTrue(agent.goal().contains("Audi A8 D3; 6.0 W12"), agent.goal());
        assertTrue(agent.goal().contains("\"sieci*\""), agent.goal());
        assertEquals("PUBLIC", agent.contract().get("sources"));
        verify(fixture.tasks).recordRootContract(eq("owner"), eq("root"), argThat(c -> "CORRECTION".equals(c.get("relation"))));
    }

    @Test void privateDeliverableIsNotWidenedToPublicSearch() throws Exception {
        var fixture = router();
        var route = route("NEW", "Find my notes about the project", deliverable(List.of("knowledge"), "PRIVATE", List.of("Project")));
        when(fixture.provider.toolChat(any(), anyList(), anyList(), any())).thenReturn(response(mapper.writeValueAsString(route)));
        fixture.engine.orchestrate("owner", "c", "r2", context("find my project notes"), brain());
        assertTrue(captureAgents(fixture).getFirst().tools().stream().noneMatch(t -> t.startsWith("web__")));
    }

    @Test void invalidDeliverableFamilyIsRepairedInsteadOfFailingThePipeline() throws Exception {
        var fixture = router();
        var invalid = route("NEW", "Research the W12 engine", deliverable(List.of("web_search"), "PUBLIC", List.of("W12")));
        var valid = route("NEW", "Research the W12 engine", deliverable(List.of("web"), "PUBLIC", List.of("W12")));
        when(fixture.provider.toolChat(any(), anyList(), anyList(), any()))
                .thenReturn(response(mapper.writeValueAsString(invalid)), response(mapper.writeValueAsString(valid)));
        assertEquals("DELEGATE", fixture.engine.orchestrate("owner", "c", "r3", context("co mi powiesz o silniku 6.0 w12?"), brain()).action());
        verify(fixture.provider, times(2)).toolChat(any(), anyList(), anyList(), any());
    }

    @Test void entityTheUserNeverMentionedIsRepairedBeforeAdmission() throws Exception {
        var fixture = router();
        var invented = route("NEW", "Research the Ferrari 6.0 W12 engine", deliverable(List.of("web"), "PUBLIC", List.of("Ferrari 6.0 W12 engine")));
        var grounded = route("NEW", "Research the 6.0 W12 engine", deliverable(List.of("web"), "PUBLIC", List.of("6.0 W12 engine")));
        when(fixture.provider.toolChat(any(), anyList(), anyList(), any()))
                .thenReturn(response(mapper.writeValueAsString(invented)), response(mapper.writeValueAsString(grounded)));
        fixture.engine.orchestrate("owner", "c", "r6", context("co mi powiesz o silniku 6.0 w12?"), brain());
        verify(fixture.provider, times(2)).toolChat(any(), anyList(), anyList(), any());
        assertEquals(List.of("6.0 W12 engine"), captureAgents(fixture).getFirst().contract().get("entities"));
        assertTrue(DeliverableValidator.ungrounded(List.of("Audi A8 D3", "6.0 L W12"), "a to samo tylko audi a8 d3? silnik 6,0 w12").isEmpty());
    }

    @Test void inventedNamesInIntentAreDetectedButCatalogVocabularyIsNot() {
        String conversation = "co mi powiesz o silniku 6.0 w12?";
        assertEquals(List.of("Mercedes", "Benz"), DeliverableValidator.ungroundedNames("search the internet for the 6.0 W12 engine used in Mercedes-Benz vehicles", conversation));
        assertTrue(DeliverableValidator.ungroundedNames("Search the user's Knowledge Vault for the W12", conversation + " Knowledge Vault").isEmpty());
        assertTrue(DeliverableValidator.droppedIdentifiers("co mi powiesz o silniku 6.0 w12?", "information on Audi A8 D3").containsAll(List.of("6.0", "w12")));
    }

    @Test void asteriskCorrectionIsComputedAgainstTheUsersOwnPreviousMessage() {
        var history = List.of(new AutonomousOrchestration.Reference("conversation", "USER", "q1", "sprawdź w sioeci"),
                new AutonomousOrchestration.Reference("conversation", "ASSISTANT", "q1", "Nie mam dostępu do systemu SIOECI."));
        var candidate = CorrectionCandidate.resolve("sieci*", history).orElseThrow();
        assertEquals("sprawdź w sieci", candidate.get("correctedPreviousMessage"));
        assertEquals("sioeci", candidate.get("replacedWord"));
        assertTrue(CorrectionCandidate.resolve("*color", List.of(new AutonomousOrchestration.Reference("conversation", "USER", "q", "what colour is it"))).isPresent());
        assertTrue(CorrectionCandidate.resolve("sieci", history).isEmpty(), "no asterisk: no mechanical correction");
        assertTrue(CorrectionCandidate.resolve("pogoda*", history).isEmpty(), "dissimilar word: no correction");
    }

    @Test void fencedOrPrefacedDecisionTextIsRecoveredWithoutInventingContent() throws Exception {
        var fixture = router();
        var valid = route("NEW", "Research the W12 engine", deliverable(List.of("web"), "PUBLIC", List.of("W12")));
        when(fixture.provider.toolChat(any(), anyList(), anyList(), any()))
                .thenReturn(response("Decision:\n```json\n" + mapper.writeValueAsString(valid) + "\n```"));
        assertEquals("DELEGATE", fixture.engine.orchestrate("owner", "c", "r4", context("co mi powiesz o silniku 6.0 w12?"), brain()).action());
        verify(fixture.provider, times(1)).toolChat(any(), anyList(), anyList(), any());
        assertTrue(StructuredJson.firstObject("{\"action\":\"DIRECT\"").isEmpty(), "truncated output must not be completed");
    }

    @Test void routerReceivesTheOriginatingObjectiveOfAContinuationChain() throws Exception {
        var fixture = router();
        var seen = new ArrayList<List<ModelMessage>>();
        when(fixture.provider.toolChat(any(), anyList(), anyList(), any())).thenAnswer(call -> {
            seen.add(call.getArgument(1));
            return response(mapper.writeValueAsString(route("CONTINUATION", "Search the internet for the Audi A8 D3 6.0 W12 engine",
                    deliverable(List.of("web"), "PUBLIC", List.of("Audi A8 D3", "6.0 W12")))));
        });
        var history = new ArrayList<AutonomousOrchestration.Reference>();
        String[][] turns = {{"USER", "co mi powiesz o silniku 6.0 w12?"}, {"ASSISTANT", "Sprawdzam."}, {"USER", "a to samo pytanie tylko dodam ze chodzi mi o audi a8 d3?"},
                {"ASSISTANT", "..."}, {"USER", "sprawdź w sioeci"}, {"ASSISTANT", "..."}};
        for (int i = 0; i < turns.length; i++) history.add(new AutonomousOrchestration.Reference("conversation", turns[i][0], "q" + i, turns[i][1]));
        fixture.engine.orchestrate("owner", "c", "r5", new AutonomousOrchestration.Context("sieci*", history, List.of(), List.of(), List.of()), brain());
        String envelope = seen.getFirst().getLast().content();
        assertTrue(envelope.contains("co mi powiesz o silniku 6.0 w12?"), envelope);
        assertTrue(envelope.contains("sprawdź w sioeci"), envelope);
        String policy = seen.getFirst().getFirst().content();
        assertTrue(policy.contains("INTENT RESOLUTION") && policy.contains("SOURCES"), "router policy must resolve continuations and declare sources");
    }

    // ---------------------------------------------------------------- worker validation & recovery

    @Test void fabricatedWorkerResultTriggersTargetedRecoveryAndValidatedSourcesReachAggregation() throws Exception {
        var store = new InMemoryCompanionStore();
        var ledger = ledger(store);
        var chat = mock(ChatService.class);
        var calls = new AtomicInteger();
        when(chat.chat(any())).thenAnswer(invocation -> {
            String message = ((com.jarvis.common.dto.ChatRequest) invocation.getArgument(0)).message();
            String task = TaskExecutionContext.current();
            if (calls.incrementAndGet() == 1) {
                assertTrue(message.contains("Required subject"), message);
                ledger.record("alice", task, new ToolRequest("knowledge", "SEARCH_CONTENT", "c", "r", "", "", Map.of("query", "W12")),
                        new ToolResult(true, "knowledge", "SEARCH_CONTENT", "r", "c", false, List.of(), "", Map.of("noResults", true, "fragments", List.of()), "", "", false, ""));
                return new ChatResponse("Silnik Mercedes-Benz W12 (V12) ma 394 KM — dane z wiarygodnych źródeł.");
            }
            assertTrue(message.contains("CORE VALIDATION FEEDBACK"), message);
            ledger.record("alice", task, new ToolRequest("web", "SEARCH_WEB", "c", "r", "", "", Map.of("query", "Audi A8 D3 6.0 W12")),
                    new ToolResult(true, "web", "SEARCH_WEB", "r", "c", false, List.of(), "", Map.of("query", "Audi A8 D3 6.0 W12",
                            "results", List.of(Map.of("url", "https://example.org/a8-w12", "title", "Audi A8 D3 6.0 W12 data", "snippet", "6.0 W12"))), "", "", false, ""));
            ledger.record("alice", task, new ToolRequest("web", "READ_WEB_PAGE", "c", "r", "", "", Map.of("url", "https://example.org/a8-w12")),
                    new ToolResult(true, "web", "READ_WEB_PAGE", "r", "c", false, List.of(), "", Map.of("url", "https://example.org/a8-w12",
                            "title", "Audi A8 D3 6.0 W12 data", "content", "The Audi A8 D3 6.0 W12 quattro technical data"), "", "", false, ""));
            return new ChatResponse("Audi A8 D3 6.0 W12 — dane techniczne według źródła. [Audi A8 D3 6.0 W12 data](https://example.org/a8-w12)");
        });
        try (var tasks = tasks(chat, store)) {
            var root = tasks.submitOrchestration("alice", "conversation", "research", "sieci*",
                    List.of(new AutonomousOrchestration.Agent("a", "Audi A8 D3 6.0 W12", SemanticOrchestrator.workerObjective(AUDI, RESEARCH_TOOLS), List.copyOf(RESEARCH_TOOLS), List.of(), AUDI)),
                    RESEARCH_TOOLS, false);
            tasks.recordRootContract("alice", root.taskId(), Map.of("resolvedIntent", AUDI.get("resolvedIntent"), "relation", "CORRECTION"));
            awaitTerminal(tasks, root.taskId());
            assertEquals(2, calls.get());
            assertEquals("COMPLETED", tasks.get("alice", root.taskId()).state());
            var worker = tasks.list("alice").stream().filter(t -> !t.taskId().equals(root.taskId())).findFirst().orElseThrow();
            assertEquals("VALIDATED", ((Map<?, ?>) tasks.info("alice", worker.taskId()).get("validation")).get("status"));
            var delivery = (TaskResultDelivery) ReflectionTestUtils.getField(tasks, "resultDelivery");
            var evidence = org.mockito.ArgumentCaptor.forClass(String.class);
            verify(delivery, times(1)).synthesize(eq("alice"), eq("conversation"), evidence.capture(), any());
            var envelope = mapper.readTree(evidence.getValue());
            assertEquals(AUDI.get("resolvedIntent"), envelope.path("resolvedIntent").asText());
            assertEquals("VALIDATED", envelope.path("outcomes").get(0).path("validation").path("status").asText());
            assertEquals("https://example.org/a8-w12", envelope.path("outcomes").get(0).path("sources").get(0).path("url").asText());
            assertEquals("PAGE_READ", envelope.path("outcomes").get(0).path("sources").get(0).path("verification").asText());
        }
    }

    @Test void stalledRecoveryEndsAsHonestPartialResultInsteadOfSuccess() throws Exception {
        var store = new InMemoryCompanionStore();
        var chat = mock(ChatService.class);
        var calls = new AtomicInteger();
        when(chat.chat(any())).thenAnswer(invocation -> {
            calls.incrementAndGet();
            return new ChatResponse("Nie znalazłem informacji w bazie wiedzy o tym silniku.");
        });
        try (var tasks = tasks(chat, store)) {
            var root = tasks.submitOrchestration("alice", "conversation", "stalled", "a to samo pytanie tylko dodam ze chodzi mi o audi a8 d3?",
                    List.of(new AutonomousOrchestration.Agent("a", "Audi A8 D3 W12", "objective", List.copyOf(RESEARCH_TOOLS), List.of(), AUDI)),
                    RESEARCH_TOOLS, false);
            awaitTerminal(tasks, root.taskId());
            assertEquals(2, calls.get(), "one targeted recovery, then diminishing-return stop");
            var worker = tasks.list("alice").stream().filter(t -> !t.taskId().equals(root.taskId())).findFirst().orElseThrow();
            assertEquals("PARTIALLY_COMPLETED", worker.state());
            assertTrue(worker.error().startsWith("ENTITY_MISMATCH") || worker.error().startsWith("INSUFFICIENT_EVIDENCE"), worker.error());
            assertNotEquals("COMPLETED", tasks.get("alice", root.taskId()).state());
        }
    }

    @Test void failedFullSynthesisRetriesCompactlyAndNeverCallsCompleteResultsIncomplete() throws Exception {
        // Production 2026-12-01 02:31: all three agents succeeded, yet the user read "Nie udało się przygotować pełnej odpowiedzi".
        for (boolean compactWorks : List.of(true, false)) {
            var store = new InMemoryCompanionStore();
            var chat = mock(ChatService.class);
            when(chat.chat(any())).thenReturn(new ChatResponse("Jutro w Warszawie 2 °C."));
            try (var tasks = tasks(chat, store)) {
                var delivery = (TaskResultDelivery) ReflectionTestUtils.getField(tasks, "resultDelivery");
                when(delivery.synthesize(anyString(), anyString(), anyString(), any())).thenThrow(new AIProviderException("CONTEXT_BUDGET_EXCEEDED: mandatory request exceeds per-slot context"));
                if (compactWorks) when(delivery.synthesize(anyString(), anyString(), anyString(), any(), eq(true))).thenReturn("Pogoda: jutro 2 °C.");
                else when(delivery.synthesize(anyString(), anyString(), anyString(), any(), eq(true))).thenThrow(new AIProviderException("REASONING_ONLY_RESPONSE"));
                var root = tasks.submitOrchestration("alice", "conversation", "weather-" + compactWorks, "pogoda",
                        List.of(new AutonomousOrchestration.Agent("a", "weather", "Pogoda jutro w Warszawie", List.of("weather__get"), List.of())), Set.of("weather__get"), false);
                awaitTerminal(tasks, root.taskId());
                var text = org.mockito.ArgumentCaptor.forClass(String.class);
                verify(delivery, timeout(5000)).deliver(eq("alice"), eq("conversation"), argThat(id -> id.startsWith("task-group/")), text.capture(), any());
                assertFalse(text.getValue().contains("Nie udało się przygotować pełnej odpowiedzi"), text.getValue());
                assertEquals(compactWorks ? "Pogoda: jutro 2 °C." : "Jutro w Warszawie 2 °C.", text.getValue());
            }
        }
    }

    @Test void synthesisPolicyForbidsExecutionReportsAndUnretrievedSources() {
        String policy = TaskResultDelivery.SYNTHESIS_POLICY;
        assertFalse(policy.contains("zależności i brakujące materiały"));
        assertTrue(policy.contains("Cite only those URLs"));
        assertTrue(policy.contains("correct it instead of defending it"));
    }

    // ---------------------------------------------------------------- admission receipt

    @Test void admissionReceiptMustNotBeAPrematureFactualAnswer() {
        String request = "co mi powiesz o silniku 6.0 w12?";
        assertTrue(AdmissionResponseGuard.acknowledgment("Jasne, już sprawdzam informacje o tym silniku.", request));
        assertFalse(AdmissionResponseGuard.acknowledgment("Silnik 6.0 W12 ma 450 KM i 560 Nm.", request));
        assertFalse(AdmissionResponseGuard.acknowledgment("Sprawdzam. ".repeat(40), request));
        assertFalse(AdmissionResponseGuard.acknowledgment("Sprawdzam: https://example.org", request));
        assertTrue(AdmissionResponseGuard.acknowledgment("Sprawdzam silnik 6.0 W12, daj mi chwilę.", request));
    }

    // ---------------------------------------------------------------- helpers

    private record Router(SemanticOrchestrator engine, AIProvider provider, CompanionTasks tasks) {}

    private Router router() {
        var provider = mock(AIProvider.class);
        when(provider.provider()).thenReturn("fake");
        var tasks = mock(CompanionTasks.class);
        when(tasks.submitOrchestration(anyString(), anyString(), anyString(), anyString(), anyList(), anySet(), eq(false)))
                .thenReturn(new CompanionTasks.Task("root", "CONVERSATION", "RUNNING", 50, null, java.time.Instant.now(), java.time.Instant.now(), null, null));
        var schemas = mock(NativeToolSchemaMapper.class);
        when(schemas.definitions(ToolIntent.NO_TOOL)).thenReturn(List.of());
        var registry = mock(ToolRegistry.class);
        when(registry.definitions()).thenReturn(List.of(
                new ToolDefinition("knowledge", "Private Knowledge Vault", List.of(
                        new ToolOperationDefinition("search_content", "Search", List.of(), false, ToolSafetyLevel.READ),
                        new ToolOperationDefinition("create_document", "Write", List.of(), true, ToolSafetyLevel.WRITE))),
                new ToolDefinition("web", "Public web", List.of(
                        new ToolOperationDefinition("search_web", "Search", List.of(), false, ToolSafetyLevel.READ),
                        new ToolOperationDefinition("read_web_page", "Read", List.of(), false, ToolSafetyLevel.READ)))));
        return new Router(new SemanticOrchestrator(List.of(provider), schemas, registry, tasks, new InMemoryCompanionStore(), mapper, true), provider, tasks);
    }

    @SuppressWarnings("unchecked")
    private List<AutonomousOrchestration.Agent> captureAgents(Router fixture) {
        var agents = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(fixture.tasks).submitOrchestration(anyString(), anyString(), anyString(), anyString(), agents.capture(), anySet(), eq(false));
        return (List<AutonomousOrchestration.Agent>) agents.getValue();
    }

    private Map<String, Object> route(String relation, String intent, Map<String, Object> deliverable) {
        var route = new LinkedHashMap<String, Object>();
        route.put("currentIntent", intent);
        route.put("relation", relation);
        route.put("action", "DELEGATE");
        route.put("answer", "");
        route.put("families", deliverable.get("families"));
        route.put("operations", List.of());
        route.put("deliverables", List.of(deliverable));
        return route;
    }

    private Map<String, Object> deliverable(List<String> families, String sources, List<String> entities) {
        return Map.of("subject", "engine", "name", "Engine research", "goal", "Find the engine specifications",
                "families", families, "requiresResearch", true, "sources", sources, "entities", entities);
    }

    private AutonomousOrchestration.Context context(String message) {
        return AutonomousOrchestration.Context.current(message);
    }

    private Brain brain() { return new Brain(BrainType.FAST, "fake", "fake-model", ""); }

    private ModelResponse response(String text) { return new ModelResponse(text, "", List.of(), "stop", new ModelUsage(10, 5, 15)); }

    private Map<String, Object> row(Map<String, Object> value) { return new LinkedHashMap<>(value); }

    private Map<String, Object> search(String query, String url, String title, String snippet) {
        return row(Map.of("kind", "WEB_SEARCH", "success", true, "query", query, "resultCount", 1,
                "results", List.of(Map.of("url", url, "title", title, "snippet", snippet))));
    }

    private Map<String, Object> page(String url, String title, String excerpt) {
        return row(Map.of("kind", "WEB_PAGE", "success", true, "url", url, "title", title, "excerpt", excerpt));
    }

    @SuppressWarnings("unchecked")
    private SourceEvidenceLedger ledger(CompanionDocumentStore store) {
        ObjectProvider<CompanionDocumentStore> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(store);
        return new SourceEvidenceLedger(provider);
    }

    private CompanionTasks tasks(ChatService chat, CompanionDocumentStore store) {
        var tasks = new CompanionTasks(chat, 2);
        tasks.configureHistory(store, mapper, new DynamicPlanService(store, mapper), 30);
        var delivery = mock(TaskResultDelivery.class);
        when(delivery.deliver(anyString(), anyString(), anyString(), anyString(), any())).thenReturn(TaskResultDelivery.Status.DELIVERED);
        when(delivery.synthesize(anyString(), anyString(), anyString(), any())).thenReturn("Odpowiedź.");
        ReflectionTestUtils.setField(tasks, "resultDelivery", delivery);
        return tasks;
    }

    private void awaitTerminal(CompanionTasks tasks, String root) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (Set.of("RUNNING", "WAITING", "QUEUED").contains(tasks.get("alice", root).state()) && System.nanoTime() < end) Thread.sleep(10);
        assertFalse(Set.of("RUNNING", "WAITING", "QUEUED").contains(tasks.get("alice", root).state()), tasks.get("alice", root).toString());
    }
}

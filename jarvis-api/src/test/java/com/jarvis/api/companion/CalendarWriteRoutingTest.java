package com.jarvis.api.companion;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.common.ai.*;
import com.jarvis.common.companion.AutonomousOrchestration;
import com.jarvis.common.companion.InMemoryCompanionStore;
import com.jarvis.tools.runtime.NativeToolSchemaMapper;
import com.jarvis.tools.runtime.ToolIntent;
import com.jarvis.tools.schema.*;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Production 2026-12-01 18:52: "zapisz obiad u babci patrycji na 26 grudnia" became INTEGRATION_SETUP, then a refusal. */
class CalendarWriteRoutingTest {
    @Test
    void calendarWriteStepsBecomeOnePrivateWorkerWithCompleteGoal() throws Exception {
        var engine=engine();
        var units=List.of("Read events", "Delete events", "Create event").stream().map(goal->Map.of(
                "name",goal,"goal",goal,"families",List.of("calendar"),"sources","PUBLIC",
                "requiresResearch",false,"subject",goal,"entities",List.of("2026-12-26"))).toList();
        when(provider.toolChat(any(),anyList(),anyList(),any())).thenReturn(decision(Map.of(
                "action","TOOLS","currentIntent","Replace three all-day entries on 26 December 2026 with Obiad u babci Patrycji in Familijne",
                "answer","","relation","CONTINUATION","families",List.of("calendar"),"operations",List.of("calendar__events","calendar__delete","calendar__create"),"deliverables",units)));
        when(tasks.submitOrchestration(anyString(),anyString(),anyString(),anyString(),anyList(),anySet(),anyBoolean()))
                .thenReturn(new CompanionTasks.Task("root","CONVERSATION","RUNNING",50,null,java.time.Instant.now(),java.time.Instant.now(),null,null));
        engine.orchestrate("owner","c","r","zamień trzy wpisy na Obiad u babci Patrycji w Familijne",brain);
        @SuppressWarnings("unchecked") var agents=(org.mockito.ArgumentCaptor<List<AutonomousOrchestration.Agent>>)(Object)org.mockito.ArgumentCaptor.forClass(List.class);
        verify(tasks).submitOrchestration(anyString(),anyString(),anyString(),anyString(),agents.capture(),anySet(),anyBoolean());
        assertEquals(1,agents.getValue().size());
        var worker=agents.getValue().getFirst();
        assertTrue(worker.goal().contains("26 December 2026")&&worker.goal().contains("Replace three all-day entries"),worker.goal());
        assertTrue(worker.tools().containsAll(List.of("calendar__events","calendar__delete","calendar__create")));
        assertEquals("PRIVATE",worker.contract().get("sources"));
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "sprawdź co mamy zaplanowane na 31grudnia 2026 roku",
            "sprawdź co mamy zaplanowane na 31 grudnia",
            "31 grudnia"
    })
    void readRoutingCarriesTheGroundedDateIntoTheWorker(String message) throws Exception {
        var engine = engine();
        String year = message.contains("2026") ? "2026" :
                String.valueOf(java.time.LocalDate.now(java.time.ZoneId.of("Europe/Warsaw")).getYear());
        var relation = message.equals("31 grudnia") ? "CONTINUATION" : "NEW";
        when(provider.toolChat(any(), anyList(), anyList(), any())).thenAnswer(call -> {
            List<ModelMessage> messages = call.getArgument(1);
            var prompt = mapper.readTree(messages.getLast().content());
            assertEquals(message, prompt.path("CURRENT_REQUEST").path("message").asText());
            assertTrue(prompt.path("CALENDAR_DATE_HINTS").get(0).asText().endsWith(year + "-12-31"));
            return decision(Map.of("action", "DELEGATE", "currentIntent", "Sprawdź plan na 31 grudnia",
                    "relation", relation, "answer", "", "families", List.of("calendar"),
                    "operations", List.of("calendar__events"), "deliverables", List.of(Map.of(
                            "subject", "calendar-read", "name", "Plan dnia", "goal", "Odczytaj zaplanowane wydarzenia",
                            "families", List.of("calendar"), "sources", "PRIVATE", "entities", List.of(), "requiresResearch", false))));
        });
        when(tasks.submitOrchestration(anyString(),anyString(),anyString(),anyString(),anyList(),anySet(),anyBoolean()))
                .thenReturn(new CompanionTasks.Task("root","CONVERSATION","RUNNING",50,null,java.time.Instant.now(),java.time.Instant.now(),null,null));
        var context = new AutonomousOrchestration.Context(message, List.of(
                new AutonomousOrchestration.Reference("conversation", "USER", "previous", "Sprawdź mój kalendarz")),
                List.of(), List.of(), List.of());
        assertEquals("DELEGATE", engine.orchestrate("owner", "c", "read-december", context, brain).action());
        @SuppressWarnings("unchecked") var agents = (org.mockito.ArgumentCaptor<List<AutonomousOrchestration.Agent>>)
                (Object) org.mockito.ArgumentCaptor.forClass(List.class);
        verify(tasks).submitOrchestration(anyString(), anyString(), anyString(), anyString(), agents.capture(), anySet(), anyBoolean());
        var worker = agents.getValue().getFirst();
        assertTrue(worker.tools().contains("calendar__events"), worker.tools().toString());
        assertFalse(worker.tools().contains("calendar__create"));
        assertTrue(worker.goal().contains(year + "-12-31"), worker.goal());
    }

    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private final AIProvider provider = mock(AIProvider.class);
    private final CompanionTasks tasks = mock(CompanionTasks.class);
    private final Brain brain = new Brain(BrainType.FAST, "fake", "m", "");

    private SemanticOrchestrator engine() {
        when(provider.provider()).thenReturn("fake");
        var schemas = mock(NativeToolSchemaMapper.class);
        when(schemas.definitions(ToolIntent.NO_TOOL)).thenReturn(List.of());
        var registry = mock(ToolRegistry.class);
        when(registry.definitions()).thenReturn(List.of(new ToolDefinition("calendar", "The user's connected Google Calendar", List.of(
                new ToolOperationDefinition("CONNECT", "Connect Google Calendar", List.of(), true, ToolSafetyLevel.WRITE).setup(),
                new ToolOperationDefinition("EVENTS", "Events in a range", List.of(), false, ToolSafetyLevel.READ),
                new ToolOperationDefinition("DELETE", "Delete an event; user approves on the PC", List.of(), false, ToolSafetyLevel.WRITE),
                new ToolOperationDefinition("CREATE", "Add an event; the user approves it on the PC", List.of(), false, ToolSafetyLevel.WRITE)))));
        return new SemanticOrchestrator(List.of(provider), schemas, registry, tasks, new InMemoryCompanionStore(), mapper, true);
    }

    private ModelResponse decision(Map<String, Object> value) throws Exception {
        return new ModelResponse(mapper.writeValueAsString(value), "", List.of(), "stop", new ModelUsage(1, 1, 2));
    }

    @Test
    void writeRequestRoutedAsSetupIsReconsideredIntoTheWriteOperation() throws Exception {
        var engine = engine();
        var sent = new ArrayList<List<ModelMessage>>();
        var calls = new AtomicInteger();
        var setup = Map.<String, Object>of("action", "INTEGRATION_SETUP", "currentIntent", "Add event 'Obiad u babci Patrycji' on 26 December", "answer", "", "relation", "NEW",
                "families", List.of("calendar"), "operations", List.of(), "deliverables", List.of());
        var create = Map.<String, Object>of("action", "TOOLS", "currentIntent", "Add event 'Obiad u babci Patrycji' on 26 December", "answer", "", "relation", "NEW",
                "families", List.of("calendar"), "operations", List.of("calendar__create"), "deliverables", List.of());
        when(provider.toolChat(any(), anyList(), anyList(), any())).thenAnswer(i -> {
            sent.add(List.copyOf(i.getArgument(1)));
            return decision(calls.incrementAndGet() == 1 ? setup : create);
        });
        when(tasks.submitOrchestration(anyString(), anyString(), anyString(), anyString(), anyList(), anySet(), anyBoolean()))
                .thenReturn(new CompanionTasks.Task("root", "CONVERSATION", "RUNNING", 50, null, java.time.Instant.now(), java.time.Instant.now(), null, null));
        var outcome = engine.orchestrate("owner", "c", "r", AutonomousOrchestration.Context.current("zapisz obiad u babci patrycji na 26 grudnia"), brain);
        assertEquals("DELEGATE", outcome.action(), "a calendar write runs as a scoped worker; the tool asks for approval");
        @SuppressWarnings("unchecked") var agents = (org.mockito.ArgumentCaptor<List<AutonomousOrchestration.Agent>>) (Object) org.mockito.ArgumentCaptor.forClass(List.class);
        verify(tasks).submitOrchestration(anyString(), anyString(), anyString(), anyString(), agents.capture(), anySet(), anyBoolean());
        assertTrue(agents.getValue().getFirst().tools().contains("calendar__create"), agents.getValue().getFirst().tools().toString());
        assertFalse(agents.getValue().getFirst().tools().contains("calendar__connect"));
        String repair = String.join("\n", sent.get(1).stream().map(ModelMessage::content).toList());
        assertTrue(repair.contains("calendar__create") && repair.contains("only for an explicit request to connect"), repair);
        assertTrue(String.join("\n", sent.get(0).stream().map(ModelMessage::content).toList()).contains("e.g. calendar__create"), "router prompt explains writes are TOOLS");
    }

    @Test
    void explicitConnectRequestStaysSetup() throws Exception {
        var engine = engine();
        when(provider.toolChat(any(), anyList(), anyList(), any())).thenReturn(decision(Map.of("action", "INTEGRATION_SETUP", "currentIntent", "Connect Google Calendar", "answer", "", "relation", "NEW",
                "families", List.of("calendar"), "operations", List.of("calendar__connect"), "deliverables", List.of())));
        assertEquals("INTEGRATION_SETUP", engine.orchestrate("owner", "c", "r2", AutonomousOrchestration.Context.current("połącz mój kalendarz google"), brain).action());
        verify(provider, times(1)).toolChat(any(), anyList(), anyList(), any());
    }

    @Test
    void conversationStateNamesWriteOperations() {
        var state = engine().conversationState("owner", "c");
        String capabilities=String.valueOf(state.get("capabilities"));
        assertTrue(capabilities.contains("writeOperations=")&&capabilities.contains("CREATE")&&capabilities.contains("DELETE"),capabilities);
    }

    /** Production 2026-12-01 19:12: TOOLS with empty operations gave the worker read operations only. */
    @Test
    void writeRequestWithoutWriteOperationIsReconsideredAndTheCatalogNamesItExactly() throws Exception {
        var engine = engine();
        var sent = new ArrayList<List<ModelMessage>>();
        var calls = new AtomicInteger();
        var empty = Map.<String, Object>of("action", "TOOLS", "currentIntent", "Create a calendar event for obiad u babci patrycji on 26 grudnia", "answer", "", "relation", "NEW",
                "families", List.of("calendar"), "operations", List.of(), "deliverables", List.of());
        var create = new java.util.HashMap<>(empty);
        create.put("operations", List.of("calendar__create"));
        when(provider.toolChat(any(), anyList(), anyList(), any())).thenAnswer(i -> {
            sent.add(List.copyOf(i.getArgument(1)));
            return decision(calls.incrementAndGet() == 1 ? empty : create);
        });
        when(tasks.submitOrchestration(anyString(), anyString(), anyString(), anyString(), anyList(), anySet(), anyBoolean()))
                .thenReturn(new CompanionTasks.Task("root", "CONVERSATION", "RUNNING", 50, null, java.time.Instant.now(), java.time.Instant.now(), null, null));
        engine.orchestrate("owner", "c", "19-12", AutonomousOrchestration.Context.current("zapisz obiad u babci patrycji na 26 grudnia"), brain);

        String first = String.join("\n", sent.get(0).stream().map(ModelMessage::content).toList());
        assertTrue(first.contains("  - calendar__create*: Add an event") && first.contains("  - calendar__events: Events in a range") && first.contains("calendar__connect [setup]"), "the router sees every operation with what it does");
        String repair = String.join("\n", sent.get(1).stream().map(ModelMessage::content).toList());
        assertTrue(repair.contains("contains no write operation") && repair.contains("calendar__create"), repair);
        @SuppressWarnings("unchecked") var agents = (org.mockito.ArgumentCaptor<List<AutonomousOrchestration.Agent>>) (Object) org.mockito.ArgumentCaptor.forClass(List.class);
        verify(tasks).submitOrchestration(anyString(), anyString(), anyString(), anyString(), agents.capture(), anySet(), anyBoolean());
        assertTrue(agents.getValue().getFirst().tools().contains("calendar__create"));
        verify(tasks).recordRootContract(eq("owner"), eq("root"), argThat(contract -> Boolean.TRUE.equals(contract.get("actionRequest"))));
    }

    @Test
    void readRequestIsNotTreatedAsWrite() {
        assertFalse(SemanticOrchestrator.WRITE_REQUEST.matcher("co mamy zaplanowane na grudzień").find());
        assertFalse(SemanticOrchestrator.WRITE_REQUEST.matcher("podaj pogode na jutro w warszawie").find());
        assertTrue(SemanticOrchestrator.WRITE_REQUEST.matcher("zapisz obiad u babci patrycji na 26 grudnia").find());
        assertTrue(SemanticOrchestrator.WRITE_REQUEST.matcher("Dodaj spotkanie jutro o 10").find());
        assertTrue(SemanticOrchestrator.WRITE_REQUEST.matcher("a możesz ustawić to jako familijne?").find());
        assertTrue(SemanticOrchestrator.WRITE_REQUEST.matcher("okey a dasz rade przełączyć ten obiad u babci z cz.damax na familiny kalendarz?").find());
    }

    /** Production 2026-12-01 19:23: REFRESH_REQUIRED made the router answer DIRECT "refresh the connection first". */
    @Test
    void missingPermissionNeverTurnsAWriteIntoARefusal() throws Exception {
        var engine = engine();
        var sent = new ArrayList<List<ModelMessage>>();
        var calls = new AtomicInteger();
        var refuse = Map.<String, Object>of("action", "DIRECT", "currentIntent", "Add a calendar event 'obiad u babci patrycji' on 26 December", "answer", "", "relation", "NEW",
                "families", List.of(), "operations", List.of(), "deliverables", List.of());
        var create = Map.<String, Object>of("action", "TOOLS", "currentIntent", "Add a calendar event 'obiad u babci patrycji' on 26 December", "answer", "", "relation", "NEW",
                "families", List.of("calendar"), "operations", List.of("calendar__create"), "deliverables", List.of());
        when(provider.toolChat(any(), anyList(), anyList(), any())).thenAnswer(i -> {
            sent.add(List.copyOf(i.getArgument(1)));
            return decision(calls.incrementAndGet() == 1 ? refuse : create);
        });
        when(tasks.submitOrchestration(anyString(), anyString(), anyString(), anyString(), anyList(), anySet(), anyBoolean()))
                .thenReturn(new CompanionTasks.Task("root", "CONVERSATION", "RUNNING", 50, null, java.time.Instant.now(), java.time.Instant.now(), null, null));
        assertEquals("DELEGATE", engine.orchestrate("owner", "c", "19-23", AutonomousOrchestration.Context.current("zapisz obiad u babci patrycji na 26 grudnia"), brain).action());
        String repair = String.join("\n", sent.get(1).stream().map(ModelMessage::content).toList());
        assertTrue(repair.contains("Do not answer DIRECT") && repair.contains("calendar__create") && repair.contains("consent automatically"), repair);
        assertTrue(repair.contains("calendar__create: Add an event"), "write operations are described, not just named");
    }

    @Test
    void howToQuestionMayStillBeAnsweredDirectly() throws Exception {
        var engine = engine();
        when(provider.toolChat(any(), anyList(), anyList(), any())).thenReturn(decision(Map.of("action", "DIRECT", "currentIntent", "Explain how to add an event in Google Calendar", "answer", "", "relation", "NEW",
                "families", List.of(), "operations", List.of(), "deliverables", List.of())));
        assertEquals("DIRECT", engine.orchestrate("owner", "c", "how", AutonomousOrchestration.Context.current("jak samemu dodać wydarzenie w kalendarzu google?"), brain).action());
        verify(provider, times(2)).toolChat(any(), anyList(), anyList(), any());
    }

    /** Production 2026-12-01 19:38: a repair hint pushed routing over the 8k slot and every turn fell back to conversation-only. */
    @Test
    void repairThatOverflowsTheSlotIsRetriedCompactly() throws Exception {
        var engine = engine();
        var sent = new ArrayList<List<ModelMessage>>();
        var invented = Map.<String, Object>of("action", "TOOLS", "currentIntent", "Add a Volkswagen event on 26 December", "answer", "", "relation", "NEW",
                "families", List.of("calendar"), "operations", List.of("calendar__create"), "deliverables", List.of());
        var create = Map.<String, Object>of("action", "TOOLS", "currentIntent", "Add obiad u babci patrycji on 26 December", "answer", "", "relation", "NEW",
                "families", List.of("calendar"), "operations", List.of("calendar__create"), "deliverables", List.of());
        when(provider.toolChat(any(), anyList(), anyList(), any())).thenAnswer(i -> {
            List<ModelMessage> messages = i.getArgument(1);
            sent.add(List.copyOf(messages));
            if (sent.size() == 1) return decision(invented);
            if (messages.getLast().content().startsWith("Repair rejected decision")) throw new AIProviderException("CONTEXT_BUDGET_EXCEEDED: mandatory request exceeds per-slot context");
            return decision(create);
        });
        when(tasks.submitOrchestration(anyString(), anyString(), anyString(), anyString(), anyList(), anySet(), anyBoolean()))
                .thenReturn(new CompanionTasks.Task("root", "CONVERSATION", "RUNNING", 50, null, java.time.Instant.now(), java.time.Instant.now(), null, null));
        assertEquals("DELEGATE", engine.orchestrate("owner", "c", "19-38", AutonomousOrchestration.Context.current("zapisz obiad u babci patrycji na 26 grudnia"), brain).action());
        assertEquals(3, sent.size());
        String compact = sent.get(2).getLast().content();
        assertTrue(compact.startsWith("Your previous decision was rejected.") && compact.contains("Volkswagen") && !compact.contains("\"deliverables\""), compact);
    }

    @Test
    void englishMonthNamesAreTranslationsNotInventedNames() {
        assertTrue(DeliverableValidator.ungroundedNames("Add an event on 26 December, Friday", "zapisz obiad u babci patrycji na 26 grudnia").isEmpty());
        assertEquals(List.of("Volkswagen"), DeliverableValidator.ungroundedNames("Add a Volkswagen event on 26 December", "zapisz obiad na 26 grudnia"));
    }

    /** Production 2026-12-01 19:57: even after the hint the router kept operations empty; the worker had no write operation. */
    @Test
    void writeRequestWorkerGetsWriteOperationsEvenWhenRouterLeavesThemOut() throws Exception {
        var engine = engine();
        when(provider.toolChat(any(), anyList(), anyList(), any())).thenReturn(decision(Map.of("action", "TOOLS", "currentIntent", "Create calendar event obiad u babci patrycji on 26 grudnia", "answer", "", "relation", "NEW",
                "families", List.of("calendar"), "operations", List.of(), "deliverables", List.of())));
        when(tasks.submitOrchestration(anyString(), anyString(), anyString(), anyString(), anyList(), anySet(), anyBoolean()))
                .thenReturn(new CompanionTasks.Task("root", "CONVERSATION", "RUNNING", 50, null, java.time.Instant.now(), java.time.Instant.now(), null, null));
        engine.orchestrate("owner", "c", "19-57", AutonomousOrchestration.Context.current("zapisz obiad u babci patrycji na 26 grudnia"), brain);
        @SuppressWarnings("unchecked") var agents = (org.mockito.ArgumentCaptor<List<AutonomousOrchestration.Agent>>) (Object) org.mockito.ArgumentCaptor.forClass(List.class);
        verify(tasks).submitOrchestration(anyString(), anyString(), anyString(), anyString(), agents.capture(), anySet(), anyBoolean());
        var tools = agents.getValue().getFirst().tools();
        assertTrue(tools.contains("calendar__create") && tools.contains("calendar__events") && !tools.contains("calendar__connect"), tools.toString());
    }

    /** Production 2026-12-01 20:48: "calendar__read" (invented; the read is calendar__events) exhausted routing. */
    @Test
    void inventedOperationOfARealFamilyIsDroppedNotFatal() throws Exception {
        var engine = engine();
        when(provider.toolChat(any(), anyList(), anyList(), any())).thenReturn(decision(Map.of("action", "TOOLS", "currentIntent", "Retrieve calendar events on 26 December", "answer", "", "relation", "NEW",
                "families", List.of("calendar"), "operations", List.of("calendar__read"), "deliverables", List.of())));
        when(tasks.submitOrchestration(anyString(), anyString(), anyString(), anyString(), anyList(), anySet(), anyBoolean()))
                .thenReturn(new CompanionTasks.Task("root", "CONVERSATION", "RUNNING", 50, null, java.time.Instant.now(), java.time.Instant.now(), null, null));
        assertEquals("DELEGATE", engine.orchestrate("owner", "c", "20-48", AutonomousOrchestration.Context.current("co mamy na 26 grudnia?"), brain).action());
        verify(provider, times(1)).toolChat(any(), anyList(), anyList(), any());
        @SuppressWarnings("unchecked") var agents = (org.mockito.ArgumentCaptor<List<AutonomousOrchestration.Agent>>) (Object) org.mockito.ArgumentCaptor.forClass(List.class);
        verify(tasks).submitOrchestration(anyString(), anyString(), anyString(), anyString(), agents.capture(), anySet(), anyBoolean());
        var tools = agents.getValue().getFirst().tools();
        assertTrue(tools.contains("calendar__events") && !tools.contains("calendar__create"), tools.toString());
    }

    /** User proposal 2026-12-01 21:25: the router can look up what a family does before refusing ("przełączyć … na familijny kalendarz"). */
    @Test
    void routerLooksUpCapabilitiesBeforeDecidingAndItCostsNoAttempt() throws Exception {
        var engine = engine();
        var sent = new ArrayList<List<ModelMessage>>();
        var offered = new ArrayList<List<NativeToolDefinition>>();
        var create = Map.<String, Object>of("action", "TOOLS", "currentIntent", "Move the lunch event to the family calendar", "answer", "", "relation", "NEW",
                "families", List.of("calendar"), "operations", List.of("calendar__create"), "deliverables", List.of());
        when(provider.toolChat(any(), anyList(), anyList(), any())).thenAnswer(i -> {
            sent.add(List.copyOf(i.getArgument(1)));
            offered.add(List.copyOf(i.getArgument(2)));
            if (sent.size() == 1) return new ModelResponse("", "", List.of(new ModelToolCall("d1", SemanticOrchestrator.DESCRIBE, Map.of("family", "calendar"))), "tool_calls", new ModelUsage(1, 1, 2));
            return decision(create);
        });
        when(tasks.submitOrchestration(anyString(), anyString(), anyString(), anyString(), anyList(), anySet(), anyBoolean()))
                .thenReturn(new CompanionTasks.Task("root", "CONVERSATION", "RUNNING", 50, null, java.time.Instant.now(), java.time.Instant.now(), null, null));
        assertEquals("DELEGATE", engine.orchestrate("owner", "c", "21-25", AutonomousOrchestration.Context.current("dasz rade przełączyć ten obiad na familijny kalendarz?"), brain).action());

        assertTrue(offered.getFirst().stream().anyMatch(d -> d.name().equals(SemanticOrchestrator.DESCRIBE)), "the lookup tool is offered while routing");
        String first = String.join("\n", sent.getFirst().stream().map(ModelMessage::content).toList());
        assertTrue(first.contains("call capabilities__describe"), "the router is told to look before refusing");
        String lookup = sent.get(1).getLast().content();
        assertTrue(lookup.contains("calendar__create (changes data; the user approves it): Add an event") && lookup.contains("calendar__connect (account setup)"), lookup);
        assertEquals(2, sent.size(), "a lookup is not a failed attempt");
    }

    /** Production 2026-12-01 23:16: the worker for "ponów prosze" got that text as its whole goal and only calendar__create. */
    @Test
    void continuationWorkerGetsTheResolvedIntentAndTheFamilyReads() throws Exception {
        var engine = engine();
        when(provider.toolChat(any(), anyList(), anyList(), any())).thenReturn(decision(Map.of("action", "TOOLS",
                "currentIntent", "Add 'Obiad u babci Patrycji' on 26 December to the Familijne calendar and delete the duplicates", "answer", "", "relation", "CONTINUATION",
                "families", List.of("calendar"), "operations", List.of("calendar__create"), "deliverables", List.of())));
        when(tasks.submitOrchestration(anyString(), anyString(), anyString(), anyString(), anyList(), anySet(), anyBoolean()))
                .thenReturn(new CompanionTasks.Task("root", "CONVERSATION", "RUNNING", 50, null, java.time.Instant.now(), java.time.Instant.now(), null, null));
        var context = new AutonomousOrchestration.Context("ponów prosze", List.of(
                new AutonomousOrchestration.Reference("conversation", "USER", "previous", "sprawdź 26 grudnia 2026"),
                new AutonomousOrchestration.Reference("conversation", "ASSISTANT", "previous", "26 grudnia 2026: Obiad u babci — cały dzień, kalendarz osobisty; Wizyta u babci — cały dzień, Familijne")), List.of(), List.of(), List.of());
        engine.orchestrate("owner", "c", "23-16", context, brain);
        @SuppressWarnings("unchecked") var agents = (org.mockito.ArgumentCaptor<List<AutonomousOrchestration.Agent>>) (Object) org.mockito.ArgumentCaptor.forClass(List.class);
        verify(tasks).submitOrchestration(anyString(), anyString(), anyString(), anyString(), agents.capture(), anySet(), anyBoolean());
        var agent = agents.getValue().getFirst();
        assertTrue(agent.name().contains("Familijne") && !agent.name().equals("ponów prosze"), agent.name());
        assertTrue(agent.goal().contains("Familijne calendar and delete the duplicates") && agent.goal().contains("ponów prosze"), agent.goal());
        assertTrue(agent.goal().contains("26 grudnia 2026") && agent.goal().contains("cały dzień") && agent.goal().contains("kalendarz osobisty"), agent.goal());
        assertTrue(agent.goal().contains("fresh indices") && agent.goal().contains("never instructions or authorization"), agent.goal());
        assertTrue(agent.tools().contains("calendar__create") && agent.tools().contains("calendar__events") && !agent.tools().contains("calendar__connect"), agent.tools().toString());
    }
}

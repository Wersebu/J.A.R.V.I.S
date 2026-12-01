package com.jarvis.api.companion;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.api.service.ChatService;
import com.jarvis.common.companion.*;
import com.jarvis.common.dto.ChatResponse;
import com.jarvis.tools.taskplan.DynamicPlanService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Production 2026-12-01 15:05: "kurs horwackiej kuny euro oraz funta" — the kuna was never delegated and the
 * aggregate silently omitted it. The coordinator must verify coverage before answering and investigate gaps.
 */
class CoverageVerificationTest {
    static final String ORIGINAL = "podaj pogode na jutro w warszawie kurs horwackiej kuny euro oraz funta brytyjskiego i sprawdź kalendarz";

    private static Map<String, Object> outcome(String name, String state, String result, String error) {
        var map = new LinkedHashMap<String, Object>();
        map.put("name", name); map.put("state", state); map.put("result", result); map.put("error", error); map.put("goal", name + " goal");
        return map;
    }

    @Test
    void modelVerdictFindsNeverDelegatedEntityAndPlansFollowUp() {
        var outcomes = List.of(outcome("exchange_rates_eur_gbp", "COMPLETED", "EUR 4.4522, GBP 5.3342", null));
        String verdict = "```json\n{\"items\":[{\"item\":\"kurs EUR\",\"status\":\"COVERED\",\"reason\":\"\"},"
                + "{\"item\":\"kurs chorwackiej kuny (HRK)\",\"status\":\"MISSING\",\"reason\":\"no outcome contains HRK\"}],"
                + "\"followUps\":[{\"item\":\"kurs chorwackiej kuny (HRK)\",\"goal\":\"Get HRK/PLN rate or explain why unavailable\",\"relatedWorker\":\"exchange_rates_eur_gbp\"}]}\n```";
        var report = CoverageVerifier.report(verdict, outcomes);
        assertThat(report.source()).isEqualTo("MODEL");
        assertThat(report.complete()).isFalse();
        assertThat(report.followUps()).singleElement().satisfies(f -> {
            assertThat(f.item()).contains("HRK");
            assertThat(f.relatedWorker()).isEqualTo("exchange_rates_eur_gbp");
        });
        String goal = CoverageVerifier.followUpGoal(ORIGINAL, report.followUps().getFirst(), "no outcome contains HRK");
        assertThat(goal).contains("kuny").contains("WHY").contains("replaced").contains("source");
    }

    /** Production 15:45: the router's interpretation ("euro and GBP") had already dropped the kuna. */
    @Test
    void routerInterpretationIsNeverPresentedAsTheRequestedItemList() {
        String input = CoverageVerifier.input(ORIGINAL, "Retrieve exchange rates for euro and GBP", List.of(outcome("exchange_rates_EUR_GBP", "COMPLETED", "EUR 4.4522, GBP 5.3342", null)));
        assertThat(input).contains("\"ORIGINAL_REQUEST\"").contains("kuny").contains("\"routerInterpretation\"").doesNotContain("resolvedIntent");
        assertThat(CoverageVerifier.POLICY).contains("word by word").contains("NEVER the list of what was asked");
    }

    @Test
    void gapWithoutFollowUpIsStillInvestigated() {
        var report = CoverageVerifier.report("{\"items\":[{\"item\":\"HRK\",\"status\":\"MISSING\",\"reason\":\"absent\"}],\"followUps\":[]}", List.of());
        assertThat(report.followUps()).extracting(CoverageVerifier.FollowUp::item).containsExactly("HRK");
    }

    @Test
    void verifierFailureKeepsDeterministicGapsAndAuthorizationIsNotResearched() {
        var outcomes = List.of(
                outcome("weather", "FAILED", null, "TIMEOUT"),
                outcome("gmail", "FAILED", null, "AUTHORIZATION_CANCELLED"),
                outcome("fx", "COMPLETED", "ok", null));
        var report = CoverageVerifier.report("not json at all", outcomes);
        assertThat(report.source()).isEqualTo("DETERMINISTIC");
        assertThat(report.items()).extracting(CoverageVerifier.Item::item).containsExactly("weather", "gmail");
        assertThat(report.followUps()).isEmpty();
        var modelPlanned = CoverageVerifier.report("{\"items\":[],\"followUps\":[{\"item\":\"weather\",\"goal\":\"retry\",\"relatedWorker\":\"weather\"},{\"item\":\"gmail\",\"goal\":\"retry\",\"relatedWorker\":\"gmail\"}]}", outcomes);
        assertThat(modelPlanned.followUps()).extracting(CoverageVerifier.FollowUp::relatedWorker).containsExactly("weather");
    }

    @Test
    void followUpsAreBounded() {
        var verdict = new StringBuilder("{\"items\":[");
        for (int i = 0; i < 6; i++) verdict.append(i == 0 ? "" : ",").append("{\"item\":\"x").append(i).append("\",\"status\":\"MISSING\",\"reason\":\"r\"}");
        verdict.append("]}");
        assertThat(CoverageVerifier.report(verdict.toString(), List.of()).followUps()).hasSize(CoverageVerifier.MAX_FOLLOW_UPS);
    }

    @Test
    void completeCoverageNeedsNoFollowUp() {
        var report = CoverageVerifier.report("{\"items\":[{\"item\":\"EUR\",\"status\":\"COVERED\",\"reason\":\"\"}],\"followUps\":[]}",
                List.of(outcome("fx", "COMPLETED", "EUR 4.45", null)));
        assertThat(report.complete()).isTrue();
        assertThat(report.followUps()).isEmpty();
    }

    @Test
    void coordinatorVerifiesInvestigatesGapOnceAndOnlyThenSynthesizes() throws Exception {
        var goals = new CopyOnWriteArrayList<String>();
        var chat = mock(ChatService.class);
        when(chat.chat(any())).thenAnswer(i -> {
            String goal = ((com.jarvis.common.dto.ChatRequest) i.getArgument(0)).message();
            goals.add(goal);
            if (goal.startsWith("Follow-up check")) return new ChatResponse("HRK_WITHDRAWN: Chorwacja zastąpiła kunę euro 1 stycznia 2023 (hnb.hr); kurs EUR podany przez NBP.");
            return new ChatResponse("RESULT_" + goal);
        });
        var store = new InMemoryCompanionStore();
        var mapper = new ObjectMapper().findAndRegisterModules();
        try (var tasks = new CompanionTasks(chat, 2)) {
            tasks.configureHistory(store, mapper, new DynamicPlanService(store, mapper), 30);
            var delivery = mock(TaskResultDelivery.class);
            when(delivery.deliver(anyString(), anyString(), anyString(), anyString(), any())).thenReturn(TaskResultDelivery.Status.DELIVERED);
            when(delivery.verifyCoverage(anyString(), anyString(), anyString())).thenReturn(
                    "{\"items\":[{\"item\":\"pogoda\",\"status\":\"COVERED\",\"reason\":\"\"},{\"item\":\"kurs EUR\",\"status\":\"COVERED\",\"reason\":\"\"},"
                            + "{\"item\":\"kurs GBP\",\"status\":\"COVERED\",\"reason\":\"\"},{\"item\":\"kalendarz\",\"status\":\"COVERED\",\"reason\":\"\"},"
                            + "{\"item\":\"kurs chorwackiej kuny\",\"status\":\"MISSING\",\"reason\":\"never retrieved\"}],"
                            + "\"followUps\":[{\"item\":\"kurs chorwackiej kuny\",\"goal\":\"Obtain HRK/PLN or explain why it is unavailable\",\"relatedWorker\":\"Kurs EUR i GBP\"}]}");
            when(delivery.synthesize(anyString(), anyString(), anyString(), any())).thenReturn("MAIN_JARVIS: pogoda, EUR, GBP, kalendarz; kuna wycofana 1.01.2023.");
            ReflectionTestUtils.setField(tasks, "resultDelivery", delivery);

            var agents = List.of(
                    new AutonomousOrchestration.Agent("weather", "Pogoda Warszawa jutro", "weather", List.of("weather__get"), List.of()),
                    new AutonomousOrchestration.Agent("fx", "Kurs EUR i GBP", "fx", List.of("exchange__rate"), List.of()),
                    new AutonomousOrchestration.Agent("calendar", "Kalendarz", "calendar", List.of("calendar__events"), List.of()));
            var root = tasks.submitOrchestration("alice", "conversation", "request", ORIGINAL, agents, Set.of("weather__get", "exchange__rate", "calendar__events"));

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!Set.of("COMPLETED", "PARTIALLY_COMPLETED", "FAILED").contains(tasks.get("alice", root.taskId()).state()) && System.nanoTime() < deadline) Thread.sleep(10);

            assertThat(tasks.get("alice", root.taskId()).state()).isEqualTo("COMPLETED");
            verify(delivery, times(1)).verifyCoverage(eq("alice"), eq("conversation"), argThat(input -> input.contains("kuny") && input.contains("RESULT_fx")));
            assertThat(goals).filteredOn(g -> g.startsWith("Follow-up check")).singleElement().satisfies(g -> assertThat(g).contains("kuny").contains("WHY"));

            var info = tasks.info("alice", root.taskId());
            assertThat(info.get("expectedAgents")).isEqualTo(4);
            assertThat((List<?>) info.get("agentTaskIds")).hasSize(4);
            var followUp = tasks.list("alice").stream().filter(t -> Objects.toString(t.result(), "").startsWith("HRK_WITHDRAWN")).findFirst().orElseThrow();
            assertThat(tasks.info("alice", followUp.taskId()).get("tools")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.collection(String.class)).contains("web__search_web", "exchange__rate").doesNotContain("calendar__events", "companion__submit");

            var evidence = org.mockito.ArgumentCaptor.forClass(String.class);
            verify(delivery, times(1)).synthesize(eq("alice"), eq("conversation"), evidence.capture(), any());
            assertThat(evidence.getValue()).contains("\"coverage\"").contains("kurs chorwackiej kuny").contains("GAP_INVESTIGATION").contains("HRK_WITHDRAWN");
            assertThat(tasks.replay("alice", 0).events().stream().filter(e -> e.type().equals("assistant.message.created")).count()).isEqualTo(1);
        }
    }
}

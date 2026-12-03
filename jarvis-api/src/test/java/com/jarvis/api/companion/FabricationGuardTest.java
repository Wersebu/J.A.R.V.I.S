package com.jarvis.api.companion;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.api.service.ChatService;
import com.jarvis.common.companion.*;
import com.jarvis.common.dto.ChatResponse;
import com.jarvis.tools.runtime.SourceEvidenceLedger;
import com.jarvis.tools.taskplan.DynamicPlanService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Production 2026-12-01 17:53: Gmail returned real mail, the worker reported "pmt@example.com" messages. */
class FabricationGuardTest {
    private static final List<Map<String, Object>> GMAIL_ROWS = List.of(Map.of("tool", "gmail", "operation", "SEARCH", "success", true,
            "observedAddresses", List.of("pmt_mars_wrigley@pmt.com.pl"), "observedTitles", List.of("Mars Wrigley Biedronka aktualizacja GRUDZIEŃ")));

    @Test
    void reportMayOnlyNameAddressesToolsReturnedOrTheUserWrote() {
        assertThat(FabricationGuard.unobservedAddresses("1. pmt_mars_wrigley@pmt.com.pl – Mars Wrigley", GMAIL_ROWS, "ostatnie maile od pmt")).isEmpty();
        assertThat(FabricationGuard.unobservedAddresses("pmt@example.com, księgowy@example.com", GMAIL_ROWS, "ostatnie maile od pmt"))
                .containsExactly("pmt@example.com", "księgowy@example.com".toLowerCase(Locale.ROOT));
        assertThat(FabricationGuard.unobservedAddresses("napisz do jan@firma.pl", List.of(), "wyślij do jan@firma.pl")).isEmpty();
        assertThat(FabricationGuard.unobservedAddresses("Kurs EUR 4,4522 PLN", List.of(), "kurs")).isEmpty();
    }

    @Test
    void ledgerRecordsIdentifiersNotContent() throws Exception {
        var store = new InMemoryCompanionStore();
        var ledger = new SourceEvidenceLedger(new org.springframework.beans.factory.support.StaticListableBeanFactory(Map.of("store", store)).getBeanProvider(CompanionDocumentStore.class));
        var data = Map.<String, Object>of("messages", List.of(Map.of("from", "PMT <pmt_mars_wrigley@pmt.com.pl>", "subject", "Mars Wrigley Biedronka aktualizacja GRUDZIEŃ", "body", "Szanowni Państwo, poufna treść")));
        ledger.record("alice", "task-1", new com.jarvis.tools.ToolRequest("gmail", "SEARCH", "c", "r", "", "", Map.of()),
                new com.jarvis.tools.ToolResult(true, "gmail", "SEARCH", "r", "c", false, List.of(), "ok", data, "", "", false, ""));
        var rows = SourceEvidenceLedger.rows(store, "alice", "task-1");
        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(String.valueOf(row.get("observedAddresses"))).isEqualTo("[pmt_mars_wrigley@pmt.com.pl]");
            assertThat(String.valueOf(row.get("observedTitles"))).isEqualTo("[Mars Wrigley Biedronka aktualizacja GRUDZIEŃ]");
            assertThat(new ObjectMapper().writeValueAsString(row)).doesNotContain("poufna");
        });
    }

    @Test
    void inventedMailIsCorrectedOnceThenDiscardedWithoutAnyText() throws Exception {
        var calls = new AtomicInteger();
        var store = new InMemoryCompanionStore();
        var chat = mock(ChatService.class);
        when(chat.chat(any())).thenAnswer(i -> {
            String task = TaskExecutionContext.current();
            store.put(new CompanionDocumentStore.Document("alice", SourceEvidenceLedger.KIND, task + "/" + String.format("%020d", calls.get()),
                    new ObjectMapper().writeValueAsString(GMAIL_ROWS.getFirst()), Instant.now()));
            calls.incrementAndGet();
            return new ChatResponse("| 2026-12-01 | pmt@example.com | Raport kwartalny |");
        });
        var mapper = new ObjectMapper().findAndRegisterModules();
        try (var tasks = new CompanionTasks(chat, 1)) {
            tasks.configureHistory(store, mapper, new DynamicPlanService(store, mapper), 30);
            var delivery = mock(TaskResultDelivery.class);
            when(delivery.deliver(anyString(), anyString(), anyString(), anyString(), any())).thenReturn(TaskResultDelivery.Status.DELIVERED);
            when(delivery.synthesize(anyString(), anyString(), anyString(), any())).thenReturn("SYNTEZA");
            ReflectionTestUtils.setField(tasks, "resultDelivery", delivery);
            var root = tasks.submitOrchestration("alice", "conversation", "request", "ostatnie 10 mejli od pmt",
                    List.of(new AutonomousOrchestration.Agent("mail", "Maile", "ostatnie 10 mejli od pmt", List.of("gmail__search"), List.of())), Set.of("gmail__search"));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (tasks.get("alice", root.taskId()).state().equals("RUNNING") && System.nanoTime() < deadline) Thread.sleep(10);

            assertThat(calls.get()).as("one corrective round, then discarded").isEqualTo(2);
            var worker = tasks.list("alice").stream().filter(t -> !t.taskId().equals(root.taskId())).findFirst().orElseThrow();
            assertThat(worker.state()).isNotEqualTo("COMPLETED");
            assertThat(Objects.toString(worker.result(), "")).doesNotContain("example.com");
            assertThat(Objects.toString(worker.error(), "")).startsWith("FABRICATED_DATA");
            var evidence = org.mockito.ArgumentCaptor.forClass(String.class);
            verify(delivery).synthesize(eq("alice"), eq("conversation"), evidence.capture(), any());
            assertThat(evidence.getValue()).doesNotContain("pmt@example.com");
        }
    }

    @Test
    void claimedChangeNeedsASuccessfulDataWrite() {
        var connectOnly = List.<Map<String, Object>>of(Map.of("tool", "calendar", "operation", "CONNECT", "success", true, "changed", true));
        var created = List.<Map<String, Object>>of(Map.of("tool", "calendar", "operation", "CREATE", "success", true, "changed", true));
        assertThat(FabricationGuard.unsupportedWriteClaim("Zapisano wydarzenie: obiad u babci Patrycji", connectOnly)).isTrue();
        assertThat(FabricationGuard.unsupportedWriteClaim("Zapisano wydarzenie: obiad u babci Patrycji", created)).isFalse();
        assertThat(FabricationGuard.unsupportedWriteClaim("Nie udało się dodać wydarzenia.", connectOnly)).isFalse();
        assertThat(FabricationGuard.unsupportedWriteClaim("Uprzednio usunięto jedyne znalezione wydarzenie — Wizyta u babci", List.of())).isTrue();
        assertThat(FabricationGuard.unsupportedWriteClaim("Usunięto wydarzenie", created)).isTrue();
        assertThat(FabricationGuard.unsupportedWriteClaim("Usunięto wydarzenie", List.of(Map.of("operation", "DELETE", "success", true, "changed", true)))).isFalse();
    }
}

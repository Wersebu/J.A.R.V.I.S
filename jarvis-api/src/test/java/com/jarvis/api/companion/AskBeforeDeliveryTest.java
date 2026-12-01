package com.jarvis.api.companion;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.api.service.ChatService;
import com.jarvis.common.companion.*;
import com.jarvis.common.dto.ChatResponse;
import com.jarvis.tools.taskplan.DynamicPlanService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.*;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** User principle 2026-12-01: when agents finish, Jarvis asks first and shows results only on request. */
class AskBeforeDeliveryTest {
    @Test
    void verifiedResultsAreOfferedThenReleasedOnceAsTheRequestingTurnsAnswer() throws Exception {
        var chat = mock(ChatService.class);
        when(chat.chat(any())).thenAnswer(i -> new ChatResponse("RESULT_" + ((com.jarvis.common.dto.ChatRequest) i.getArgument(0)).message()));
        var store = new InMemoryCompanionStore();
        var mapper = new ObjectMapper().findAndRegisterModules();
        try (var tasks = new CompanionTasks(chat, 2)) {
            tasks.configureHistory(store, mapper, new DynamicPlanService(store, mapper), 30);
            tasks.askBeforeDelivery(true);
            var delivery = mock(TaskResultDelivery.class);
            var delivered = new ArrayList<String>();
            when(delivery.deliver(anyString(), anyString(), anyString(), anyString(), any())).thenAnswer(i -> { delivered.add(i.getArgument(2) + "|" + i.getArgument(3)); return TaskResultDelivery.Status.DELIVERED; });
            when(delivery.verifyCoverage(anyString(), anyString(), anyString())).thenReturn("{\"items\":[{\"item\":\"kurs EUR\",\"status\":\"COVERED\",\"reason\":\"\"},{\"item\":\"kalendarz\",\"status\":\"COVERED\",\"reason\":\"\"}],\"followUps\":[]}");
            when(delivery.synthesize(anyString(), anyString(), anyString(), any())).thenAnswer(i -> { java.util.function.Consumer<String> visible = i.getArgument(3); visible.accept("PEŁNA ODPOWIEDŹ"); return "PEŁNA ODPOWIEDŹ"; });
            ReflectionTestUtils.setField(tasks, "resultDelivery", delivery);

            var root = tasks.submitOrchestration("alice", "conversation", "request", "podaj kurs euro i kalendarz na grudzien",
                    List.of(new AutonomousOrchestration.Agent("fx", "Kurs", "fx", List.of(), List.of()), new AutonomousOrchestration.Agent("cal", "Kalendarz", "cal", List.of(), List.of())), Set.of());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (tasks.get("alice", root.taskId()).state().equals("RUNNING") && System.nanoTime() < deadline) Thread.sleep(10);

            assertThat(tasks.get("alice", root.taskId()).state()).isEqualTo("COMPLETED");
            assertThat(delivered).singleElement().satisfies(d -> {
                assertThat(d).startsWith("task-offer/").contains("Wyniki są gotowe").contains("kurs EUR").contains("Pokazać je teraz?");
                assertThat(d).doesNotContain("PEŁNA ODPOWIEDŹ");
            });
            var events = tasks.replay("alice", 0).events();
            assertThat(events.stream().filter(e -> e.type().equals("assistant.message.delta"))).as("held results are never streamed").isEmpty();
            assertThat(events.stream().filter(e -> e.type().equals("assistant.message.created")).map(e -> String.valueOf(((Map<?, ?>) e.payload()).get("kind")))).containsExactly("AGGREGATE_OFFER");
            assertThat(String.valueOf(tasks.info("alice", root.taskId()).get("aggregationState"))).isEqualTo("PREPARED");

            assertThat(tasks.hasPendingResults("alice", "conversation")).isTrue();
            assertThat(tasks.hasPendingResults("alice", "other")).isFalse();
            assertThat(tasks.claimPendingResults("alice", "conversation", "user-turn-2")).isEqualTo("PEŁNA ODPOWIEDŹ");
            assertThat(tasks.hasPendingResults("alice", "conversation")).isFalse();
            assertThat(tasks.claimPendingResults("alice", "conversation", "user-turn-3")).isNull();
            assertThat(String.valueOf(tasks.info("alice", root.taskId()).get("aggregationState"))).isEqualTo("DELIVERED");
            assertThat(delivered).hasSize(1);
        }
    }

    /** Production 2026-12-01 19:13: a failed action was split into words, researched on the web and then "offered" in English. */
    @Test
    void failedActionIsReportedAtOnceWithoutResearchFollowUps() throws Exception {
        var chat = mock(ChatService.class);
        when(chat.chat(any())).thenThrow(new IncompleteTaskException("NO_WRITE_OPERATION", null));
        var store = new InMemoryCompanionStore();
        var mapper = new ObjectMapper().findAndRegisterModules();
        try (var tasks = new CompanionTasks(chat, 1)) {
            tasks.configureHistory(store, mapper, new DynamicPlanService(store, mapper), 30);
            tasks.askBeforeDelivery(true);
            var delivery = mock(TaskResultDelivery.class);
            var kinds = new ArrayList<String>();
            when(delivery.deliver(anyString(), anyString(), anyString(), anyString(), any())).thenAnswer(i -> { kinds.add(i.getArgument(2)); return TaskResultDelivery.Status.DELIVERED; });
            when(delivery.verifyCoverage(anyString(), anyString(), anyString())).thenReturn("{\"items\":[{\"item\":\"obiad\",\"status\":\"MISSING\",\"reason\":\"failed\"},{\"item\":\"u babci patrycji\",\"status\":\"MISSING\",\"reason\":\"failed\"}],"
                    + "\"followUps\":[{\"item\":\"obiad\",\"goal\":\"research obiad\",\"relatedWorker\":\"\"}]}");
            when(delivery.synthesize(anyString(), anyString(), anyString(), any())).thenReturn("Nie udało się dodać wydarzenia.");
            ReflectionTestUtils.setField(tasks, "resultDelivery", delivery);
            var root = tasks.submitOrchestration("alice", "conversation", "request", "zapisz obiad u babci patrycji na 26 grudnia",
                    List.of(new AutonomousOrchestration.Agent("cal", "Dodanie wydarzenia", "add", List.of(), List.of())), Set.of());
            tasks.recordRootContract("alice", root.taskId(), Map.of("resolvedIntent", "add event", "actionRequest", true));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (tasks.get("alice", root.taskId()).state().equals("RUNNING") && System.nanoTime() < deadline) Thread.sleep(10);
            assertThat(tasks.list("alice")).as("no web research of words of an action").hasSize(2);
            assertThat(kinds).singleElement().satisfies(k -> assertThat(k).startsWith("task-group/"));
            assertThat(tasks.hasPendingResults("alice", "conversation")).isFalse();
        }
    }

    /** The result of an action the user ordered (a calendar event added) is reported at once, never held. */
    @Test
    void writeActionResultsAreDeliveredImmediately() throws Exception {
        var chat = mock(ChatService.class);
        when(chat.chat(any())).thenReturn(new ChatResponse("Dodano: Obiad u babci Patrycji, 26 grudnia"));
        var store = new InMemoryCompanionStore();
        var mapper = new ObjectMapper().findAndRegisterModules();
        try (var tasks = new CompanionTasks(chat, 1)) {
            tasks.configureHistory(store, mapper, new DynamicPlanService(store, mapper), 30);
            tasks.askBeforeDelivery(true);
            var delivery = mock(TaskResultDelivery.class);
            var kinds = new ArrayList<String>();
            when(delivery.deliver(anyString(), anyString(), anyString(), anyString(), any())).thenAnswer(i -> { kinds.add(i.getArgument(2)); return TaskResultDelivery.Status.DELIVERED; });
            when(delivery.synthesize(anyString(), anyString(), anyString(), any())).thenReturn("Dodałem obiad u babci Patrycji na 26 grudnia.");
            ReflectionTestUtils.setField(tasks, "resultDelivery", delivery);
            var root = tasks.submitOrchestration("alice", "conversation", "request", "zapisz obiad u babci patrycji na 26 grudnia",
                    List.of(new AutonomousOrchestration.Agent("cal", "Dodanie wydarzenia", "add", List.of("calendar__create"), List.of())), Set.of("calendar__events"));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (tasks.get("alice", root.taskId()).state().equals("RUNNING") && System.nanoTime() < deadline) Thread.sleep(10);
            assertThat(kinds).singleElement().satisfies(k -> assertThat(k).startsWith("task-group/"));
            assertThat(tasks.hasPendingResults("alice", "conversation")).isFalse();
        }
    }
}

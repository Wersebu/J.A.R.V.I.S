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

/** Production 2026-12-01 18:36: 15 December events, the answer showed 6 "because of a display limit". */
class SectionedSynthesisTest {
    @Test
    void resultsThatDoNotFitAreSynthesizedPerOutcomeWithTheirCompleteContent() throws Exception {
        var events = new StringBuilder();
        for (int i = 1; i <= 200; i++) events.append("| ").append(i).append(" | Wydarzenie numer ").append(i).append(" | 2026-12-").append(1 + i % 28).append(" |\n");
        String calendar = events.toString();
        assertThat(calendar.length()).isGreaterThan(6000);
        var chat = mock(ChatService.class);
        when(chat.chat(any())).thenAnswer(i -> new ChatResponse(((com.jarvis.common.dto.ChatRequest) i.getArgument(0)).message().equals("cal") ? calendar : "EUR 4,4522 PLN"));
        var store = new InMemoryCompanionStore();
        var mapper = new ObjectMapper().findAndRegisterModules();
        var inputs = new CopyOnWriteArrayList<String>();
        try (var tasks = new CompanionTasks(chat, 2)) {
            tasks.configureHistory(store, mapper, new DynamicPlanService(store, mapper), 30);
            var delivery = mock(TaskResultDelivery.class);
            when(delivery.deliver(anyString(), anyString(), anyString(), anyString(), any())).thenReturn(TaskResultDelivery.Status.DELIVERED);
            when(delivery.synthesize(anyString(), anyString(), anyString(), any())).thenAnswer(i -> {
                String input = i.getArgument(2);
                inputs.add(input);
                String part = input.contains("Wydarzenie numer 200") ? "## Kalendarz (200)" : "## Kursy";
                java.util.function.Consumer<String> visible = i.getArgument(3);
                visible.accept(part);
                return part;
            });
            ReflectionTestUtils.setField(tasks, "resultDelivery", delivery);
            var root = tasks.submitOrchestration("alice", "conversation", "request", "kurs euro i kalendarz na grudzień",
                    List.of(new AutonomousOrchestration.Agent("fx", "Kurs", "fx", List.of(), List.of()), new AutonomousOrchestration.Agent("cal", "Kalendarz", "cal", List.of(), List.of())), Set.of());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (tasks.get("alice", root.taskId()).state().equals("RUNNING") && System.nanoTime() < deadline) Thread.sleep(10);

            assertThat(inputs).hasSize(2);
            var calendarSection = mapper.readTree(inputs.stream().filter(s -> s.contains("Wydarzenie numer 200")).findFirst().orElseThrow());
            assertThat(calendarSection.path("outcomes")).hasSize(1);
            assertThat(calendarSection.path("outcomes").get(0).path("result").asText()).isEqualTo(calendar);
            assertThat(calendarSection.path("outcomes").get(0).path("truncated").asBoolean()).isFalse();
            assertThat(calendarSection.path("section").path("of").asInt()).isEqualTo(2);
            assertThat(tasks.get("alice", root.taskId()).result()).contains("## Kursy").contains("## Kalendarz (200)");
        }
    }
}

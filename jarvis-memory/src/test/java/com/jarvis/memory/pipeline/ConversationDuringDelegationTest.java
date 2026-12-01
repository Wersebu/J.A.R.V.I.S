package com.jarvis.memory.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.common.ai.*;
import com.jarvis.common.dto.ChatRequest;
import com.jarvis.common.event.CognitiveEventBus;
import com.jarvis.common.memory.ConversationMessage;
import com.jarvis.common.memory.ConversationMessageStatus;
import com.jarvis.common.memory.MessageRole;
import com.jarvis.common.model.ActiveModelService;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Production 2026-12-01 15:05: "7*8?" sent while a three-agent group was running was correctly routed
 * DIRECT, but the conversation reply failed and the user saw "Cognitive pipeline failed".
 * Conversation must always answer while workers run.
 */
class ConversationDuringDelegationTest {

    private static PipelineContext routedDirect(String longAssistantTurn) {
        var brain = new Brain(BrainType.FAST, "fake", "m", "");
        var history = new ArrayList<ConversationMessage>();
        history.add(new ConversationMessage(UUID.randomUUID(), "c", "r0", MessageRole.USER, "podaj pogode na jutro w warszawie i sprawdź kalendarz", Instant.now(), 0, com.jarvis.common.memory.ConversationMessageType.CHAT, ConversationMessageStatus.FINAL));
        history.add(new ConversationMessage(UUID.randomUUID(), "c", "r0", MessageRole.ASSISTANT, longAssistantTurn, Instant.now(), 0, com.jarvis.common.memory.ConversationMessageType.CHAT, ConversationMessageStatus.FINAL));
        var state = Map.<String, Object>of("activeTasks", List.of(Map.of("name", "weather_tomorrow_warsaw", "state", "RUNNING")));
        return PipelineContext.initial("c", "r1", new ChatRequest("c", "7*8?"), e -> { }, e -> { })
                .withExecution(null, brain)
                .withConversation(history)
                .withMetadata("conversationSystemPrompt", "You are J.A.R.V.I.S. " + "identity ".repeat(400))
                .withMetadata("semanticOrchestration", true).withMetadata("orchestrationAction", "DIRECT")
                .withMetadata("semanticConversationOnly", true).withMetadata("companionState", state);
    }

    private static ModelExecutionStage stage(AIProvider provider) {
        return new ModelExecutionStage(List.of(provider), c -> "PROMPT", new MainModelActionParser(new ObjectMapper()), mock(CognitiveEventBus.class),
                mock(ActiveModelService.class), new AttachmentRetrievalIntentDetector());
    }

    @Test
    void fullContextFailureIsRetriedCompactlyAndAnswered() {
        var seen = new ArrayList<List<ModelMessage>>();
        var provider = mock(AIProvider.class);
        when(provider.provider()).thenReturn("fake");
        when(provider.toolChat(any(), anyList(), anyList(), any())).thenAnswer(i -> {
            seen.add(List.copyOf(i.getArgument(1)));
            if (seen.size() == 1) throw new AIProviderException("CONTEXT_BUDGET_EXCEEDED: mandatory request exceeds per-slot context");
            return new ModelResponse("7 × 8 = 56", "", List.of(), "stop", new ModelUsage(1, 1, 2));
        });
        var result = stage(provider).execute(routedDirect("| a | b |\n".repeat(2000)));

        assertThat(result.response()).isEqualTo("7 × 8 = 56");
        assertThat(seen).hasSize(2);
        String compact = String.join("\n", seen.get(1).stream().map(ModelMessage::content).toList());
        String full = String.join("\n", seen.get(0).stream().map(ModelMessage::content).toList());
        assertThat(compact.length()).isLessThan(full.length() / 4);
        assertThat(compact).contains("AUTHORITATIVE_COMPANION_OBSERVATION").contains("7*8?").doesNotContain("identity identity identity");
    }

    @Test
    void repeatedFailureDegradesToHonestNoticeNeverPipelineFailure() {
        var provider = mock(AIProvider.class);
        when(provider.provider()).thenReturn("fake");
        when(provider.toolChat(any(), anyList(), anyList(), any()))
                .thenReturn(new ModelResponse("", "", List.of(), "stop", new ModelUsage(1, 0, 1)));
        var result = stage(provider).execute(routedDirect("Zajmuję się tym w tej chwili."));

        assertThat(result.response()).contains("Spróbuj").doesNotContain("Cognitive pipeline failed");
        assertThat(result.metadata()).containsEntry("deterministicFailureNotice", true);
    }

    @Test
    void cancellationStillPropagates() {
        var provider = mock(AIProvider.class);
        when(provider.provider()).thenReturn("fake");
        when(provider.toolChat(any(), anyList(), anyList(), any())).thenThrow(new AIProviderException("CANCELLED"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> stage(provider).execute(routedDirect("x")))
                .hasMessageContaining("CANCELLED");
    }

    /** Production 2026-12-01 19:59: a reply that executed nothing said "Zapisano wydarzenie". */
    @Test
    void conversationOnlyReplyNeverClaimsAWrite() {
        var provider = mock(AIProvider.class);
        when(provider.provider()).thenReturn("fake");
        when(provider.toolChat(any(), anyList(), anyList(), any())).thenReturn(new ModelResponse("Zapisano wydarzenie: obiad u babci Patrycji w dniu 26 grudnia.", "", List.of(), "stop", new ModelUsage(1, 1, 2)));
        var result = stage(provider).execute(routedDirect("x"));
        assertThat(result.response()).contains("Nic nie zostało zapisane");
    }

    /** Production 2026-12-01 21:07: with results held, the conversation answered "no events on 26 Dec" from nothing. */
    @Test
    void conversationOnlyNeverStatesPrivateDataAndKnowsResultsAreHeld() {
        var seen = new ArrayList<List<ModelMessage>>();
        var provider = mock(AIProvider.class);
        when(provider.provider()).thenReturn("fake");
        when(provider.toolChat(any(), anyList(), anyList(), any())).thenAnswer(i -> { seen.add(List.copyOf(i.getArgument(1))); return new ModelResponse("Wyniki czekają — napisz „tak”, a je pokażę.", "", List.of(), "stop", new ModelUsage(1, 1, 2)); });
        stage(provider).execute(routedDirect("x").withMetadata("pendingResultsHeld", true));
        String prompt = String.join("\n", seen.getFirst().stream().map(ModelMessage::content).toList());
        assertThat(prompt).contains("never state what their calendar, mail, tasks or files contain").contains("prepared and waiting");
    }
}

package com.jarvis.memory.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.common.ai.*;
import com.jarvis.common.dto.ChatRequest;
import com.jarvis.common.event.CognitiveEventBus;
import com.jarvis.common.event.CognitiveEventType;
import com.jarvis.common.memory.ConversationMessage;
import com.jarvis.common.memory.MessageRole;
import com.jarvis.common.model.ActiveModelService;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * While delegated research runs, the Conversation Agent may only acknowledge it. Production showed
 * GPT-OSS answering the research question in full (with false specifications) before the agent
 * finished, producing two contradictory answers.
 */
class ModelExecutionStageAdmissionReceiptTest {

    @Test
    void prematureFactualAnswerIsWithheldAndOnlyAShortReceiptIsStreamed() {
        var provider = provider(
                "Silnik 6.0 W12 to jednostka o mocy 450 KM i momencie 560 Nm, stosowana w latach 2004-2010.",
                "Jasne, już sprawdzam to w sieci.");
        var bus = mock(CognitiveEventBus.class);
        var streamed = new ArrayList<String>();
        doAnswer(i -> { if (i.getArgument(0) == CognitiveEventType.ANSWER_TOKEN) streamed.add((String) ((Map<?, ?>) i.getArgument(4)).get("text")); return null; })
                .when(bus).publish(any(), anyString(), anyString(), any(), anyMap());
        var result = stage(provider, bus).execute(admitted());
        assertThat(result.response()).isEqualTo("Jasne, już sprawdzam to w sieci.");
        assertThat(String.join("", streamed)).isEqualTo("Jasne, już sprawdzam to w sieci.").doesNotContain("450");
        assertThat(result.metadata()).containsEntry("admissionReceipt", true);
    }

    @Test
    void receiptGenerationDoesNotReceiveHistoryOrAnAnswerableQuestion() {
        var seen = new ArrayList<List<ModelMessage>>();
        var provider = mock(AIProvider.class);
        when(provider.provider()).thenReturn("fake");
        when(provider.toolChat(any(), anyList(), anyList(), any())).thenAnswer(i -> {
            seen.add(List.copyOf(i.getArgument(1)));
            return new ModelResponse("Już sprawdzam.", "", List.of(), "stop", new ModelUsage(5, 3, 8));
        });
        stage(provider, mock(CognitiveEventBus.class)).execute(admitted());
        var messages = seen.getFirst();
        assertThat(messages).noneMatch(m -> m.content().startsWith("Historical reference"));
        assertThat(messages.getLast().content()).contains("(data)").contains("Write the acknowledgment now");
        assertThat(messages.stream().map(ModelMessage::content)).anyMatch(c -> c.contains("Do NOT answer the question"));
    }

    @Test
    void persistentlyInvalidReceiptDegradesToMinimalAcknowledgmentInsteadOfFailingTheTurn() {
        String essay = "Silnik W12 6.0 ma 450 KM. ".repeat(20);
        var provider = provider(essay, essay);
        var result = stage(provider, mock(CognitiveEventBus.class)).execute(admitted());
        assertThat(result.response()).isNotBlank().doesNotContain("450");
        assertThat(result.response()).startsWith("Jasne");
    }

    private AIProvider provider(String first, String second) {
        var provider = mock(AIProvider.class);
        when(provider.provider()).thenReturn("fake");
        when(provider.toolChat(any(), anyList(), anyList(), any())).thenReturn(
                new ModelResponse(first, "", List.of(), "stop", new ModelUsage(5, 30, 35)),
                new ModelResponse(second, "", List.of(), "stop", new ModelUsage(5, 3, 8)));
        return provider;
    }

    private PipelineContext admitted() {
        var history = List.of(
                new ConversationMessage(MessageRole.USER, "co mi powiesz o silniku 6.0 w12?", Instant.now()),
                new ConversationMessage(MessageRole.ASSISTANT, "Wcześniejsza odpowiedź.", Instant.now()));
        return PipelineContext.initial("c", "r", new ChatRequest("c", "sprawdź w sieci"), e -> { }, e -> { })
                .withExecution(null, new Brain(BrainType.FAST, "fake", "gpt-oss:20b", ""))
                .withConversation(history)
                .withMetadata("semanticOrchestration", true)
                .withMetadata("orchestrationAction", "DELEGATE")
                .withMetadata("semanticConversationOnly", true)
                .withMetadata("delegatedTaskId", "root")
                .withMetadata("resolvedIntent", "Search the internet for the 6.0 W12 engine")
                .withMetadata("conversationSystemPrompt", "You are J.A.R.V.I.S.");
    }

    private ModelExecutionStage stage(AIProvider provider, CognitiveEventBus bus) {
        return new ModelExecutionStage(List.of(provider), context -> "PROMPT", new MainModelActionParser(new ObjectMapper()),
                bus, mock(ActiveModelService.class), new AttachmentRetrievalIntentDetector());
    }
}

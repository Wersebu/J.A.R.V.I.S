package com.jarvis.common.ai;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** "2+2?" on llama.cpp (2026-12-01 01:48): one rejected reply ended the turn without telling the model why. */
class VisibleModelStreamProtocolRepairTest {
    static final class Rejected extends AIProviderException implements GenerationProtocolFailure {
        Rejected() { super("BACKEND_ERROR: {category=OUTPUT_PARSE_ERROR}"); }
        public String category() { return "OUTPUT_PARSE_ERROR"; }
    }

    @Test
    void rejectedOutputFormatIsFedBackOnceAndTheAnswerIsRegenerated() {
        var provider = mock(AIProvider.class);
        when(provider.provider()).thenReturn("llamacpp");
        when(provider.supportsStreamingChat()).thenReturn(true);
        var sent = new ArrayList<List<ModelMessage>>();
        when(provider.streamChat(any(), anyList(), anyList(), anyMap(), any(), any())).thenAnswer(i -> {
            sent.add(List.copyOf(i.getArgument(1)));
            if (sent.size() == 1) throw new Rejected();
            java.util.function.Consumer<ModelStreamEvent> sink = i.getArgument(5);
            sink.accept(ModelStreamEvent.content("4"));
            return new ModelResponse("4", "", List.of(), "stop", new ModelUsage(10, 1, 11));
        });
        var visible = new StringBuilder();
        var response = VisibleModelStream.conversation(provider, new Brain(BrainType.FAST, "llamacpp", "m", ""),
                List.of(ModelMessage.system("You are J.A.R.V.I.S."), ModelMessage.user("2+2?")), AIJobType.MAIN_MODEL, visible::append, false);
        assertEquals("4", response.content());
        assertEquals("4", visible.toString());
        assertEquals(2, sent.size());
        assertTrue(sent.get(1).stream().anyMatch(m -> m.content().startsWith("Your previous response was rejected by the inference server (OUTPUT_PARSE_ERROR)")
                && m.content().contains("plain natural-language text")), "the retry carries the corrective feedback");
        assertTrue(sent.get(0).stream().noneMatch(m -> m.content().contains("rejected by the inference server")));
    }

    @Test
    void secondRejectionPropagatesForTheCallerToHandle() {
        var provider = mock(AIProvider.class);
        when(provider.provider()).thenReturn("llamacpp");
        when(provider.supportsStreamingChat()).thenReturn(true);
        when(provider.streamChat(any(), anyList(), anyList(), anyMap(), any(), any())).thenThrow(new Rejected());
        assertThrows(Rejected.class, () -> VisibleModelStream.conversation(provider, new Brain(BrainType.FAST, "llamacpp", "m", ""),
                List.of(ModelMessage.user("2+2?")), AIJobType.MAIN_MODEL, text -> { }, false));
        verify(provider, times(2)).streamChat(any(), anyList(), anyList(), anyMap(), any(), any());
    }
}

package com.jarvis.api.websocket;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.api.service.ChatService;
import com.jarvis.common.dto.ChatRequest;
import com.jarvis.common.event.CognitiveEvent;
import com.jarvis.common.event.CognitiveEventType;
import com.jarvis.tools.mcp.McpServerManager;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.TextMessage;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

class AnswerStreamLifecycleTest {
    @Test
    void visiblePolishTextReachesTheSocketBeforeCompletionWithoutMixingReasoning() throws Exception {
        var json = new ObjectMapper().findAndRegisterModules();
        var service = mock(ChatService.class);
        var firstPartSent = new CountDownLatch(1);
        var allowFinish = new CountDownLatch(1);
        var terminalReceived = new CountDownLatch(1);
        var capture = new CopyOnWriteArrayList<JsonNode>();
        var id = UUID.randomUUID().toString();
        var messageId = UUID.randomUUID().toString();
        var session = new TestWebSocketSession("test-session");
        session.getAttributes().put("jarvis.userId", "stream-test-user");
        session.onSend(frame -> {
            try {
                var node = json.readTree(frame.getPayload().toString());
                capture.add(node);
                if (List.of("COMPLETED", "ERROR", "CANCELLED").contains(node.path("type").asText())) {
                    terminalReceived.countDown();
                }
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        });
        doAnswer(call -> {
            ChatRequest request = call.getArgument(0);
            Consumer<CognitiveEvent> sink = call.getArgument(1);
            sink.accept(event(id, request, CognitiveEventType.THINKING_TOKEN, "not visible", messageId));
            sink.accept(event(id, request, CognitiveEventType.ANSWER_TOKEN, "Zażółć ", messageId));
            firstPartSent.countDown();
            if (!allowFinish.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Test did not release Core");
            sink.accept(event(id, request, CognitiveEventType.ANSWER_TOKEN, "gęślą jaźń.", messageId));
            return null;
        }).when(service).stream(any(), any());

        try (var registry = new ChatRunRegistry(json, Duration.ZERO, 64, Duration.ofMinutes(1))) {
            var handler = new JarvisWebSocketHandler(service, json, new WebSocketWindowsMcpBridgeGateway(json),
                    mock(McpServerManager.class), registry);
            try {
                handler.handleTextMessage(session, new TextMessage(json.writeValueAsString(
                        Map.of("requestId", id, "conversationId", "stream-test", "message", "Odpowiedz po polsku"))));
                assertThat(firstPartSent.await(3, TimeUnit.SECONDS)).isTrue();
                assertThat(visible(capture)).containsExactly("Zażółć ");
                assertThat(terminalReceived.getCount()).isEqualTo(1);
                allowFinish.countDown();
                assertThat(terminalReceived.await(3, TimeUnit.SECONDS)).isTrue();
                assertThat(visible(capture)).containsExactly("Zażółć ", "gęślą jaźń.");
                var requestFrames = capture.stream()
                        .filter(frame -> frame.path("streamScope").asText().equals("REQUEST")).toList();
                assertThat(requestFrames).allSatisfy(frame -> {
                    assertThat(frame.path("requestId").asText()).isEqualTo(id);
                    assertThat(frame.path("conversationId").asText()).isEqualTo("stream-test");
                });
                assertThat(requestFrames.stream().map(frame -> frame.path("seq").asInt()).toList())
                        .containsExactly(1, 2, 3, 4, 5, 6);
                assertThat(requestFrames.getLast().path("type").asText()).isEqualTo("COMPLETED");
                assertThat(requestFrames.getLast().path("messageId").asText()).isEqualTo(messageId);
            } finally {
                allowFinish.countDown();
            }
        }
    }

    private static CognitiveEvent event(String requestId, ChatRequest request, CognitiveEventType type, String text, String messageId) {
        return new CognitiveEvent(requestId, request.conversationId(), Instant.now(), type,
                "TOKEN", text, null, null, null, Map.of("text", text, "messageId", messageId));
    }

    private static List<String> visible(List<JsonNode> frames) {
        return frames.stream().filter(node -> node.path("event").asText().equals("ANSWER_TOKEN"))
                .map(node -> node.path("metadata").path("text").asText()).toList();
    }
}

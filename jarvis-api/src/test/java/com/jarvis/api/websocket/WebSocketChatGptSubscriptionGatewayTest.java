package com.jarvis.api.websocket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.common.ai.AIProviderException;
import com.jarvis.common.ai.ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent;
import org.junit.jupiter.api.*;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class WebSocketChatGptSubscriptionGatewayTest {

    ObjectMapper mapper = new ObjectMapper();
    WebSocketWindowsMcpBridgeGateway mcpBridge;
    WebSocketChatGptSubscriptionGateway gateway;

    @BeforeEach
    void setup() {
        mcpBridge = mock(WebSocketWindowsMcpBridgeGateway.class);
        when(mcpBridge.isBridgeConnected()).thenReturn(true);
        when(mcpBridge.codingRequest(anyString(), anyMap(), any(Duration.class)))
                .thenReturn(Map.of("status", "sent"));
        gateway = new WebSocketChatGptSubscriptionGateway(mapper, mcpBridge);
    }

    @Test
    void isAvailableDelegatesToBridge() {
        assertThat(gateway.isAvailable()).isTrue();
        when(mcpBridge.isBridgeConnected()).thenReturn(false);
        assertThat(gateway.isAvailable()).isFalse();
    }

    @Test
    void streamChatCollectsEventsUntilCompleted() throws Exception {
        var requestId = new AtomicReference<String>();
        when(mcpBridge.codingRequest(anyString(), anyMap(), any(Duration.class)))
                .thenAnswer(invocation -> {
                    @SuppressWarnings("unchecked")
                    var payload = (Map<String, Object>) invocation.getArgument(1);
                    var frame = mapper.readTree((String) payload.get("frame"));
                    requestId.set(frame.path("requestId").asText());
                    return Map.of("status", "sent");
                });

        var chunks = new ArrayList<String>();
        var executor = Executors.newSingleThreadExecutor();
        var future = executor.submit(() ->
                gateway.streamChat("req-1", "gpt-6-luna",
                        List.of(Map.of("type", "message", "role", "user", "content", "hello")),
                        List.of(), "Be JARVIS",
                        event -> {
                            if (event.type() == ChatGptStreamEvent.Type.CONTENT_DELTA) {
                                chunks.add(event.text());
                            }
                        },
                        Duration.ofSeconds(10)));

        Thread.sleep(100);
        String rid = requestId.get();
        assertThat(rid).isNotNull();

        simulateEvent(rid, "first_token", Map.of());
        simulateEvent(rid, "content_delta", Map.of("text", "Cześć"));
        simulateEvent(rid, "content_delta", Map.of("text", " Jarvis!"));
        simulateEvent(rid, "completed", Map.of(
                "finishReason", "stop",
                "estimatedInputTokens", 50,
                "estimatedOutputTokens", 10,
                "totalDurationMs", 1500));

        var result = future.get(5, TimeUnit.SECONDS);
        assertThat(chunks).containsExactly("Cześć", " Jarvis!");
        assertThat(result.content()).isEqualTo("Cześć Jarvis!");
        assertThat(result.finishReason()).isEqualTo("stop");
        assertThat(result.estimatedInputTokens()).isEqualTo(50);

        executor.shutdownNow();
    }

    @Test
    void streamChatFailsOnError() throws Exception {
        when(mcpBridge.codingRequest(anyString(), anyMap(), any(Duration.class)))
                .thenAnswer(invocation -> {
                    @SuppressWarnings("unchecked")
                    var payload = (Map<String, Object>) invocation.getArgument(1);
                    var frame = mapper.readTree((String) payload.get("frame"));
                    var rid = frame.path("requestId").asText();
                    CompletableFuture.runAsync(() -> {
                        try { Thread.sleep(50); } catch (InterruptedException ignored) {}
                        simulateEvent(rid, "failed", Map.of(
                                "error", "subscription_sharing_usage_limit_exceeded",
                                "errorCode", "USAGE_LIMIT"));
                    });
                    return Map.of("status", "sent");
                });

        assertThatThrownBy(() -> gateway.streamChat("req-err", "gpt-6-luna",
                List.of(Map.of("type", "message", "role", "user", "content", "test")),
                List.of(), "", event -> {}, Duration.ofSeconds(5)))
                .isInstanceOf(AIProviderException.class)
                .hasMessageContaining("USAGE_LIMIT");
    }

    @Test
    void handleDisconnectFailsActiveRequests() throws Exception {
        when(mcpBridge.codingRequest(anyString(), anyMap(), any(Duration.class)))
                .thenAnswer(invocation -> {
                    CompletableFuture.runAsync(() -> {
                        try { Thread.sleep(100); } catch (InterruptedException ignored) {}
                        gateway.handleDisconnect();
                    });
                    return Map.of("status", "sent");
                });

        assertThatThrownBy(() -> gateway.streamChat("req-dc", "gpt-6-luna",
                List.of(Map.of("type", "message", "role", "user", "content", "test")),
                List.of(), "", event -> {}, Duration.ofSeconds(5)))
                .isInstanceOf(AIProviderException.class)
                .hasMessageContaining("DISCONNECTED");
    }

    @Test
    void throwsWhenBridgeUnavailable() {
        when(mcpBridge.isBridgeConnected()).thenReturn(false);
        assertThatThrownBy(() -> gateway.listModels(Duration.ofSeconds(5)))
                .isInstanceOf(AIProviderException.class)
                .hasMessageContaining("BRIDGE_UNAVAILABLE");
    }

    private void simulateEvent(String requestId, String eventType, Map<String, Object> extra) {
        var node = mapper.createObjectNode();
        node.put("type", "CHATGPT_INFERENCE_EVENT");
        node.put("requestId", requestId);
        node.put("eventType", eventType);
        extra.forEach((key, value) -> {
            if (value instanceof String s) node.put(key, s);
            else if (value instanceof Integer i) node.put(key, i);
            else if (value instanceof Long l) node.put(key, l);
        });
        gateway.handleInferenceEvent(null, node);
    }
}

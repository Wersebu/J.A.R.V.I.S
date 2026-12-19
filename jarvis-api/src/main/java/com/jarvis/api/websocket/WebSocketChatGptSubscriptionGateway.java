package com.jarvis.api.websocket;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.common.ai.AIProviderException;
import com.jarvis.common.ai.ChatGptSubscriptionBridgeGateway;
import com.jarvis.common.ai.ModelToolCall;
import com.jarvis.common.auth.CurrentUserContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/**
 * WebSocket-based implementation of the ChatGPT Subscription bridge.
 *
 * <p>Protocol version: 1.0.0
 *
 * <p>Core sends typed JSON frames to the connected Windows client and receives
 * streamed events back. Each request is identified by a unique requestId for
 * correlation. The Windows side holds all OAuth tokens and makes the actual
 * Responses API calls.
 *
 * <h3>Message types (Core → Windows):</h3>
 * <ul>
 *   <li>{@code CHATGPT_LIST_MODELS} — request available models</li>
 *   <li>{@code CHATGPT_INFERENCE_REQUEST} — start a streaming inference</li>
 *   <li>{@code CHATGPT_CANCEL_GENERATION} — cancel in-progress inference</li>
 *   <li>{@code CHATGPT_SESSION_STATUS} — query auth/session state</li>
 * </ul>
 *
 * <h3>Message types (Windows → Core):</h3>
 * <ul>
 *   <li>{@code CHATGPT_LIST_MODELS_RESPONSE} — model list result</li>
 *   <li>{@code CHATGPT_INFERENCE_EVENT} — streaming event (delta/completed/failed)</li>
 *   <li>{@code CHATGPT_SESSION_STATUS_RESPONSE} — session state reply</li>
 * </ul>
 */
@Service
public class WebSocketChatGptSubscriptionGateway implements ChatGptSubscriptionBridgeGateway {

    private static final Logger LOG = LoggerFactory.getLogger(WebSocketChatGptSubscriptionGateway.class);
    static final String PROTOCOL_VERSION = "1.0.0";
    private static final Duration RESPONSE_SLACK = Duration.ofSeconds(5);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final ObjectMapper objectMapper;
    private final WebSocketWindowsMcpBridgeGateway mcpBridge;

    private final Map<String, StreamingRequest> activeRequests = new ConcurrentHashMap<>();

    public WebSocketChatGptSubscriptionGateway(ObjectMapper objectMapper,
                                                WebSocketWindowsMcpBridgeGateway mcpBridge) {
        this.objectMapper = objectMapper;
        this.mcpBridge = mcpBridge;
    }

    @Override
    public boolean isAvailable() {
        return mcpBridge.isBridgeConnected();
    }

    @Override
    public String sessionStatus() {
        if (!isAvailable()) return "BRIDGE_UNAVAILABLE";
        try {
            var response = sendAndWait("CHATGPT_SESSION_STATUS", Map.of(), Duration.ofSeconds(10));
            return response.path("status").asText("UNKNOWN");
        } catch (Exception e) {
            LOG.debug("[CHATGPT_BRIDGE] session status check failed: {}", e.getMessage());
            return "BRIDGE_UNAVAILABLE";
        }
    }

    @Override
    public List<ChatGptModel> listModels(Duration timeout) {
        requireConnected();
        var response = sendAndWait("CHATGPT_LIST_MODELS", Map.of(), timeout);
        var models = new ArrayList<ChatGptModel>();
        for (var node : response.path("models")) {
            if (!node.path("id").asText("").isBlank()) {
                var capabilities = new ArrayList<String>();
                for (var cap : node.path("capabilities")) {
                    capabilities.add(cap.asText());
                }
                models.add(new ChatGptModel(
                        node.path("id").asText(),
                        node.path("displayName").asText(node.path("id").asText()),
                        capabilities));
            }
        }
        LOG.info("[CHATGPT_BRIDGE] listModels returned {} models", models.size());
        return List.copyOf(models);
    }

    @Override
    public ChatGptStreamResult streamChat(String requestId, String model,
                                           List<Map<String, Object>> input,
                                           List<Map<String, Object>> tools,
                                           String instructions,
                                           Consumer<ChatGptStreamEvent> sink,
                                           Duration timeout) {
        requireConnected();

        String owner = CurrentUserContext.currentUserId().orElse(CurrentUserContext.LOCAL_USER_ID);
        var request = new StreamingRequest(requestId, owner, sink);
        activeRequests.put(requestId, request);

        try {
            var payload = new LinkedHashMap<String, Object>();
            payload.put("model", model);
            payload.put("input", input);
            if (!tools.isEmpty()) payload.put("tools", tools);
            if (instructions != null && !instructions.isBlank()) {
                payload.put("instructions", instructions);
            }
            payload.put("stream", true);
            payload.put("store", false);
            payload.put("protocolVersion", PROTOCOL_VERSION);

            send("CHATGPT_INFERENCE_REQUEST", requestId, payload);

            LOG.info("[CHATGPT_BRIDGE] inference started requestId={} model={}", requestId, model);

            try {
                if (!request.completionLatch.await(
                        timeout.plus(RESPONSE_SLACK).toMillis(), TimeUnit.MILLISECONDS)) {
                    throw new AIProviderException(
                            "CHATGPT_INFERENCE_TIMEOUT: no response within " + timeout);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AIProviderException("CANCELLED");
            }

            if (request.error != null) {
                throw request.error;
            }

            LOG.info("[CHATGPT_BRIDGE] inference completed requestId={} ttft={}ms total={}ms",
                    requestId, request.timeToFirstTokenMs, request.totalDurationMs);

            return new ChatGptStreamResult(
                    request.content.toString(),
                    request.toolCalls,
                    request.finishReason,
                    request.estimatedInputTokens,
                    request.estimatedOutputTokens,
                    request.timeToFirstTokenMs,
                    request.totalDurationMs);

        } finally {
            activeRequests.remove(requestId);
        }
    }

    @Override
    public void cancelGeneration(String requestId) {
        try {
            send("CHATGPT_CANCEL_GENERATION", requestId, Map.of());
            LOG.info("[CHATGPT_BRIDGE] cancel sent requestId={}", requestId);
        } catch (Exception e) {
            LOG.debug("[CHATGPT_BRIDGE] cancel failed requestId={}: {}", requestId, e.getMessage());
        }
    }

    /**
     * Called by JarvisWebSocketHandler when it receives a CHATGPT_INFERENCE_EVENT frame.
     */
    public void handleInferenceEvent(WebSocketSession session, JsonNode root) {
        String requestId = root.path("requestId").asText("");
        var request = activeRequests.get(requestId);
        if (request == null) {
            LOG.debug("[CHATGPT_BRIDGE] stale inference event requestId={}", requestId);
            return;
        }
        if (session != null) {
            String sender = sessionOwner(session);
            if (!request.owner.equals(sender)) {
                LOG.warn("[CHATGPT_BRIDGE] rejected inference event from wrong user requestId={} expected={} sender={}",
                        requestId, request.owner, sender);
                return;
            }
        }

        String eventType = root.path("eventType").asText("");
        try {
            switch (eventType) {
                case "first_token" -> {
                    request.timeToFirstTokenMs = root.path("ttftMs").asLong(0);
                    request.sink.accept(new ChatGptStreamEvent(
                            ChatGptStreamEvent.Type.FIRST_TOKEN, "", "", "", Map.of()));
                }
                case "content_delta" -> {
                    String text = root.path("text").asText("");
                    request.content.append(text);
                    request.sink.accept(new ChatGptStreamEvent(
                            ChatGptStreamEvent.Type.CONTENT_DELTA, text, "", "", Map.of()));
                }
                case "tool_arguments_delta" -> {
                    request.sink.accept(new ChatGptStreamEvent(
                            ChatGptStreamEvent.Type.TOOL_ARGUMENTS_DELTA,
                            root.path("text").asText(""),
                            root.path("callId").asText(""),
                            root.path("name").asText(""),
                            Map.of()));
                }
                case "tool_call_complete" -> {
                    request.sink.accept(new ChatGptStreamEvent(
                            ChatGptStreamEvent.Type.TOOL_CALL_COMPLETE,
                            "",
                            root.path("callId").asText(""),
                            root.path("name").asText(""),
                            Map.of()));
                }
                case "completed" -> {
                    request.finishReason = root.path("finishReason").asText("stop");
                    request.estimatedInputTokens = root.path("estimatedInputTokens").asInt(0);
                    request.estimatedOutputTokens = root.path("estimatedOutputTokens").asInt(0);
                    request.totalDurationMs = root.path("totalDurationMs").asLong(0);
                    if (root.has("toolCalls")) {
                        var calls = new ArrayList<ModelToolCall>();
                        for (var call : root.path("toolCalls")) {
                            calls.add(new ModelToolCall(
                                    call.path("id").asText(""),
                                    call.path("name").asText(""),
                                    objectMapper.convertValue(call.path("arguments"), MAP_TYPE)));
                        }
                        request.toolCalls = List.copyOf(calls);
                    }
                    request.sink.accept(new ChatGptStreamEvent(
                            ChatGptStreamEvent.Type.COMPLETED, "", "", "",
                            Map.of("finishReason", request.finishReason)));
                    request.completionLatch.countDown();
                }
                case "failed" -> {
                    String errorMsg = root.path("error").asText("CHATGPT_GENERATION_FAILED");
                    String errorCode = root.path("errorCode").asText("");
                    request.error = new AIProviderException(
                            errorCode.isBlank() ? errorMsg : errorCode + ": " + errorMsg);
                    request.sink.accept(new ChatGptStreamEvent(
                            ChatGptStreamEvent.Type.FAILED, errorMsg, "", "", Map.of()));
                    request.completionLatch.countDown();
                }
                case "stream_interrupted" -> {
                    String reason = root.path("reason").asText("stream_interrupted");
                    request.error = new AIProviderException(
                            "CHATGPT_STREAM_INTERRUPTED: " + reason);
                    request.sink.accept(new ChatGptStreamEvent(
                            ChatGptStreamEvent.Type.STREAM_INTERRUPTED, reason, "", "",
                            Map.of()));
                    request.completionLatch.countDown();
                }
                default -> LOG.debug("[CHATGPT_BRIDGE] unknown event type: {}", eventType);
            }
        } catch (RuntimeException e) {
            request.error = e instanceof AIProviderException ? (AIProviderException) e
                    : new AIProviderException("EVENT_PROCESSING_FAILED: " + e.getMessage());
            request.completionLatch.countDown();
        }
    }

    /**
     * Called by JarvisWebSocketHandler when it receives a CHATGPT_LIST_MODELS_RESPONSE
     * or CHATGPT_SESSION_STATUS_RESPONSE.
     */
    public void handleResponse(JsonNode root) {
        String requestId = root.path("requestId").asText("");
        var pending = pendingResponses.remove(requestId);
        if (pending != null) {
            pending.complete(root.path("payload"));
        }
    }

    /** Fail pending requests belonging to the disconnecting user. */
    public void handleDisconnect(String owner) {
        var error = new AIProviderException("CHATGPT_BRIDGE_DISCONNECTED");
        activeRequests.values().stream()
                .filter(request -> request.owner.equals(owner))
                .forEach(request -> {
                    request.error = error;
                    request.completionLatch.countDown();
                });
    }

    /** Fail all pending requests (legacy no-arg for backward compat during tests). */
    public void handleDisconnect() {
        var error = new AIProviderException("CHATGPT_BRIDGE_DISCONNECTED");
        activeRequests.values().forEach(request -> {
            request.error = error;
            request.completionLatch.countDown();
        });
    }

    private static String sessionOwner(WebSocketSession session) {
        Object owner = session.getAttributes().get("jarvis.userId");
        return owner == null || String.valueOf(owner).isBlank()
                ? CurrentUserContext.LOCAL_USER_ID : String.valueOf(owner);
    }

    private final Map<String, CompletableFuture<JsonNode>> pendingResponses =
            new ConcurrentHashMap<>();

    private JsonNode sendAndWait(String type, Map<String, Object> payload, Duration timeout) {
        String requestId = UUID.randomUUID().toString();
        var future = new CompletableFuture<JsonNode>();
        pendingResponses.put(requestId, future);
        try {
            send(type, requestId, payload);
            return future.get(timeout.plus(RESPONSE_SLACK).toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new AIProviderException("CHATGPT_BRIDGE_TIMEOUT: " + type);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AIProviderException("CANCELLED");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof AIProviderException ape) throw ape;
            throw new AIProviderException("CHATGPT_BRIDGE_FAILED: " + e.getMessage());
        } finally {
            pendingResponses.remove(requestId);
        }
    }

    private void send(String type, String requestId, Map<String, Object> payload) {
        // Reuse the existing MCP bridge WebSocket; the Windows handler dispatches by type
        try {
            var message = new LinkedHashMap<String, Object>();
            message.put("type", type);
            message.put("requestId", requestId);
            message.put("payload", payload);
            var json = objectMapper.writeValueAsString(message);
            mcpBridge.codingRequest("CHATGPT_BRIDGE_FORWARD", Map.of("frame", json),
                    Duration.ofSeconds(5));
        } catch (Exception e) {
            throw new AIProviderException("CHATGPT_BRIDGE_SEND_FAILED: " + e.getMessage());
        }
    }

    private void requireConnected() {
        if (!isAvailable()) {
            throw new AIProviderException(
                    "CHATGPT_BRIDGE_UNAVAILABLE: Windows client is not connected");
        }
    }

    private static final class StreamingRequest {
        final String requestId;
        final String owner;
        final Consumer<ChatGptStreamEvent> sink;
        final CountDownLatch completionLatch = new CountDownLatch(1);
        final StringBuilder content = new StringBuilder();
        volatile List<ModelToolCall> toolCalls = List.of();
        volatile String finishReason = "";
        volatile int estimatedInputTokens;
        volatile int estimatedOutputTokens;
        volatile long timeToFirstTokenMs;
        volatile long totalDurationMs;
        volatile AIProviderException error;

        StreamingRequest(String requestId, String owner, Consumer<ChatGptStreamEvent> sink) {
            this.requestId = requestId;
            this.owner = owner;
            this.sink = sink;
        }
    }
}

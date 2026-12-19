package com.jarvis.common.ai;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Core-side gateway for ChatGPT Subscription inference proxied through the Windows client.
 *
 * <p>OAuth tokens remain on the Windows device. Core never sees, stores or transmits them.
 * The Windows client performs the actual Responses API call and streams events back.
 */
public interface ChatGptSubscriptionBridgeGateway {

    /** Whether the Windows bridge is connected and has ChatGPT subscription capability. */
    boolean isAvailable();

    /** Session status: AUTHENTICATED, UNAUTHENTICATED, SESSION_EXPIRED, BRIDGE_UNAVAILABLE. */
    String sessionStatus();

    /**
     * Lists models available on the user's ChatGPT subscription account.
     *
     * @param timeout maximum wait
     * @return model descriptors with id, displayName, and declared capabilities
     */
    List<ChatGptModel> listModels(Duration timeout);

    /**
     * Streams a chat completion through the Windows client's ChatGPT subscription.
     *
     * @param requestId unique request identifier for correlation
     * @param model model slug (e.g. "gpt-6-luna")
     * @param input Responses API input items (translated from ModelMessage)
     * @param tools function tool definitions, empty when no tools are needed
     * @param instructions developer instructions (replaces system messages)
     * @param sink receives streaming events
     * @param timeout maximum generation time
     * @return final response with usage metrics
     */
    ChatGptStreamResult streamChat(
            String requestId,
            String model,
            List<Map<String, Object>> input,
            List<Map<String, Object>> tools,
            String instructions,
            Consumer<ChatGptStreamEvent> sink,
            Duration timeout
    );

    /**
     * Cancels an in-progress generation on the Windows side.
     *
     * @param requestId the request to cancel
     */
    void cancelGeneration(String requestId);

    record ChatGptModel(String id, String displayName, List<String> capabilities) {
        public ChatGptModel {
            id = id == null ? "" : id;
            displayName = displayName == null ? id : displayName;
            capabilities = capabilities == null ? List.of() : List.copyOf(capabilities);
        }
    }

    record ChatGptStreamEvent(Type type, String text, String itemId, String name,
                               Map<String, Object> metadata) {
        public enum Type {
            FIRST_TOKEN,
            CONTENT_DELTA,
            TOOL_ARGUMENTS_DELTA,
            TOOL_CALL_COMPLETE,
            COMPLETED,
            FAILED,
            STREAM_INTERRUPTED
        }

        public ChatGptStreamEvent {
            text = text == null ? "" : text;
            itemId = itemId == null ? "" : itemId;
            name = name == null ? "" : name;
            metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
        }
    }

    record ChatGptStreamResult(
            String content,
            List<ModelToolCall> toolCalls,
            String finishReason,
            int estimatedInputTokens,
            int estimatedOutputTokens,
            long timeToFirstTokenMs,
            long totalDurationMs
    ) {
        public ChatGptStreamResult {
            content = content == null ? "" : content;
            toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
            finishReason = finishReason == null ? "" : finishReason;
        }
    }
}

package com.jarvis.inference;

import com.jarvis.common.ai.*;
import com.jarvis.common.dto.ChatResponse;
import com.jarvis.common.event.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * AIProvider that proxies inference to the user's ChatGPT subscription through the Windows bridge.
 *
 * <p>OAuth tokens never leave the Windows device. Core sends translated Responses API input
 * through the WebSocket bridge; the Windows client calls POST /v1/responses and streams
 * events back. This engine translates between Core's ModelMessage/ModelToolCall world and
 * the Responses API input/output format.
 *
 * <p>SDK constraints (preview):
 * <ul>
 *   <li>stream: true, store: false are mandatory</li>
 *   <li>No "system" role — use developer messages or instructions field</li>
 *   <li>No previous_response_id over HTTP — full history in input each time</li>
 *   <li>response.completed is the only success signal</li>
 * </ul>
 */
@Service
public class ChatGptSubscriptionEngine implements AIProvider {

    private static final Logger LOG = LoggerFactory.getLogger(ChatGptSubscriptionEngine.class);
    private static final String PROVIDER_ID = "chatgpt-subscription";
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(300);

    private final InferenceEngineManager manager;
    private final EngineAccessGate gate;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ChatGptSubscriptionBridgeGateway bridge;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ModelGateway gateway;

    @org.springframework.beans.factory.annotation.Autowired
    public ChatGptSubscriptionEngine(InferenceEngineManager manager, EngineAccessGate gate) {
        this.manager = manager;
        this.gate = gate;
    }

    ChatGptSubscriptionEngine(InferenceEngineManager manager, EngineAccessGate gate,
                               ChatGptSubscriptionBridgeGateway bridge) {
        this.manager = manager;
        this.gate = gate;
        this.bridge = bridge;
    }

    @Override
    public String provider() {
        return PROVIDER_ID;
    }

    @Override
    public boolean supportsStreamingChat() {
        return true;
    }

    @Override
    public ChatResponse chat(Brain brain, String prompt) {
        var result = toolChat(brain, List.of(ModelMessage.user(prompt)), List.of(), AIJobType.CHAT);
        return new ChatResponse(result.content());
    }

    @Override
    public void stream(String conversation, Brain brain, String prompt, ChatEventSink sink) {
        stream(conversation, brain, prompt, AIJobType.CHAT, List.of(), sink);
    }

    @Override
    public void stream(String conversation, Brain brain, String prompt, AIJobType job,
                       List<ImageAttachment> images, ChatEventSink sink) {
        long start = System.nanoTime();
        var result = streamChat(brain, List.of(ModelMessage.user(prompt, images)),
                List.of(), Map.of(), job, event -> {
                    if (event.type() == ModelStreamEvent.Type.CONTENT) {
                        sink.publish(TokenEvent.create(conversation, event.text()));
                    }
                });
        sink.publish(GenerationFinishedEvent.create(conversation,
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start),
                brain.type(), brain.model(),
                result.usage().promptTokens(), result.usage().completionTokens(), null));
    }

    @Override
    public ModelResponse toolChat(Brain brain, List<ModelMessage> messages,
                                   List<NativeToolDefinition> tools, AIJobType job) {
        return streamChat(brain, messages, tools, Map.of(), job, event -> {});
    }

    @Override
    public ModelResponse streamChat(Brain brain, List<ModelMessage> messages,
                                     List<NativeToolDefinition> tools,
                                     Map<String, Object> schema, AIJobType job,
                                     Consumer<ModelStreamEvent> sink) {
        requireBridge();
        try (var lease = gate.enter(provider());
             var admission = gateway == null ? null : gateway.acquire(job, provider())) {

            var selection = manager.selection();
            if (!selection.engine().equals(PROVIDER_ID)
                    || !selection.model().equals(brain.model())) {
                throw new AIProviderException("STALE_CONFIGURATION");
            }

            String requestId = UUID.randomUUID().toString();

            String instructions = extractInstructions(messages);
            List<Map<String, Object>> input = translateInput(messages);
            List<Map<String, Object>> toolDefs = translateTools(tools);

            long started = System.nanoTime();
            long[] firstToken = {0};
            StringBuilder content = new StringBuilder();
            StringBuilder reasoning = new StringBuilder();
            Map<String, ToolAccumulator> toolAccumulators = new LinkedHashMap<>();
            AtomicBoolean completed = new AtomicBoolean(false);
            String[] finishReason = {""};

            var result = bridge.streamChat(requestId, brain.model(), input, toolDefs,
                    instructions, event -> {
                        if (Thread.currentThread().isInterrupted()) {
                            bridge.cancelGeneration(requestId);
                            throw new AIProviderException("CANCELLED");
                        }
                        switch (event.type()) {
                            case FIRST_TOKEN -> {
                                firstToken[0] = System.nanoTime();
                                sink.accept(new ModelStreamEvent(
                                        ModelStreamEvent.Type.FIRST_TOKEN, "", "", ""));
                            }
                            case CONTENT_DELTA -> {
                                if (firstToken[0] == 0) {
                                    firstToken[0] = System.nanoTime();
                                    sink.accept(new ModelStreamEvent(
                                            ModelStreamEvent.Type.FIRST_TOKEN, "", "", ""));
                                }
                                content.append(event.text());
                                sink.accept(ModelStreamEvent.content(event.text()));
                            }
                            case TOOL_ARGUMENTS_DELTA -> {
                                var acc = toolAccumulators.computeIfAbsent(event.itemId(),
                                        id -> new ToolAccumulator(id, event.name()));
                                acc.arguments.append(event.text());
                                sink.accept(new ModelStreamEvent(
                                        ModelStreamEvent.Type.TOOL_ARGUMENTS_DELTA,
                                        event.text(), event.itemId(), event.name()));
                            }
                            case TOOL_CALL_COMPLETE -> {
                                sink.accept(new ModelStreamEvent(
                                        ModelStreamEvent.Type.TOOL_CALL_COMPLETE,
                                        "", event.itemId(), event.name()));
                            }
                            case COMPLETED -> {
                                completed.set(true);
                                finishReason[0] = event.metadata()
                                        .getOrDefault("finishReason", "stop").toString();
                            }
                            case FAILED -> {
                                String error = event.text().isBlank()
                                        ? "CHATGPT_GENERATION_FAILED" : event.text();
                                throw new AIProviderException(error);
                            }
                            case STREAM_INTERRUPTED -> {
                                throw new AIProviderException(
                                        "CHATGPT_STREAM_INTERRUPTED: " + event.text());
                            }
                        }
                    }, DEFAULT_TIMEOUT);

            if (!completed.get()) {
                throw new AIProviderException(
                        "INCOMPLETE_GENERATION: response.completed event not received");
            }

            List<ModelToolCall> toolCalls = buildToolCalls(toolAccumulators);

            if (content.toString().isBlank() && toolCalls.isEmpty()) {
                throw new AIProviderException("EMPTY_RESPONSE");
            }

            var usage = new ModelUsage(
                    result.estimatedInputTokens(),
                    result.estimatedOutputTokens(),
                    result.estimatedInputTokens() + result.estimatedOutputTokens());

            manager.metrics(started, firstToken[0], usage);

            return new ModelResponse(content.toString(), reasoning.toString(),
                    toolCalls, finishReason[0], usage);

        }
    }

    private void requireBridge() {
        if (bridge == null || !bridge.isAvailable()) {
            throw new AIProviderException(
                    "CHATGPT_BRIDGE_UNAVAILABLE: Windows client is not connected or "
                            + "ChatGPT subscription is not authenticated");
        }
    }

    /**
     * Extracts system/developer messages as a combined instructions string.
     * The Responses API does not accept "system" role messages — they go into
     * the instructions field or as developer-role input items.
     */
    static String extractInstructions(List<ModelMessage> messages) {
        var sb = new StringBuilder();
        for (var msg : messages) {
            if ("system".equals(msg.role())) {
                if (!sb.isEmpty()) sb.append("\n\n");
                sb.append(msg.content());
            }
        }
        return sb.toString();
    }

    /**
     * Translates Core's ModelMessage list into Responses API input items.
     * System messages become developer messages; tool messages carry their call_id.
     */
    static List<Map<String, Object>> translateInput(List<ModelMessage> messages) {
        var input = new ArrayList<Map<String, Object>>();
        for (var msg : messages) {
            if ("system".equals(msg.role())) {
                continue; // handled via instructions
            }
            var item = new LinkedHashMap<String, Object>();
            if ("user".equals(msg.role())) {
                item.put("type", "message");
                item.put("role", "user");
                if (msg.images().isEmpty()) {
                    item.put("content", msg.content());
                } else {
                    var parts = new ArrayList<Map<String, Object>>();
                    parts.add(Map.of("type", "input_text", "text", msg.content()));
                    for (var image : msg.images()) {
                        String mediaType = image.base64Data().startsWith("/9j/")
                                ? "image/jpeg" : "image/png";
                        parts.add(Map.of("type", "input_image", "image_url",
                                "data:" + mediaType + ";base64," + image.base64Data()));
                    }
                    item.put("content", parts);
                }
            } else if ("assistant".equals(msg.role())) {
                item.put("type", "message");
                item.put("role", "assistant");
                item.put("content", msg.content());
                if (!msg.toolCalls().isEmpty()) {
                    var outputItems = new ArrayList<Map<String, Object>>();
                    if (!msg.content().isBlank()) {
                        outputItems.add(Map.of("type", "message", "role", "assistant",
                                "content", msg.content()));
                    }
                    for (var call : msg.toolCalls()) {
                        outputItems.add(Map.of(
                                "type", "function_call",
                                "call_id", call.id(),
                                "name", call.name(),
                                "arguments", serializeArguments(call.arguments())));
                    }
                    input.addAll(outputItems);
                    continue;
                }
            } else if ("tool".equals(msg.role())) {
                item.put("type", "function_call_output");
                item.put("call_id", msg.toolCallId());
                item.put("output", msg.content());
            } else {
                item.put("type", "message");
                item.put("role", msg.role());
                item.put("content", msg.content());
            }
            input.add(item);
        }
        return List.copyOf(input);
    }

    static List<Map<String, Object>> translateTools(List<NativeToolDefinition> tools) {
        if (tools == null || tools.isEmpty()) return List.of();
        var result = new ArrayList<Map<String, Object>>();
        for (var tool : tools) {
            result.add(Map.of(
                    "type", "function",
                    "name", tool.name(),
                    "description", tool.description(),
                    "parameters", tool.parameters()));
        }
        return List.copyOf(result);
    }

    private List<ModelToolCall> buildToolCalls(Map<String, ToolAccumulator> accumulators) {
        if (accumulators.isEmpty()) return List.of();
        var calls = new ArrayList<ModelToolCall>();
        for (var acc : accumulators.values()) {
            try {
                var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
                var args = mapper.readValue(acc.arguments.toString(),
                        new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {});
                calls.add(new ModelToolCall(acc.id, acc.name, args));
            } catch (Exception e) {
                throw new AIProviderException("INVALID_TOOL_ARGUMENTS: " + acc.name);
            }
        }
        return List.copyOf(calls);
    }

    private static String serializeArguments(Map<String, Object> arguments) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper()
                    .writeValueAsString(arguments);
        } catch (Exception e) {
            return "{}";
        }
    }

    private static final class ToolAccumulator {
        final String id;
        final String name;
        final StringBuilder arguments = new StringBuilder();

        ToolAccumulator(String id, String name) {
            this.id = id;
            this.name = name == null ? "" : name;
        }
    }
}

package com.jarvis.inference;

import com.jarvis.common.ai.*;
import org.junit.jupiter.api.*;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ChatGptSubscriptionEngineTest {

    InferenceEngineManager manager;
    EngineAccessGate gate;
    StubBridge bridge;
    ChatGptSubscriptionEngine engine;
    Brain brain = new Brain(BrainType.FAST, "chatgpt-subscription", "gpt-6-luna", "");

    @BeforeEach
    void setup() {
        manager = mock(InferenceEngineManager.class);
        when(manager.selection()).thenReturn(new InferenceControl.Selection(
                "config-1", "chatgpt-subscription", "gpt-6-luna", Map.of()));
        gate = new EngineAccessGate();
        try (var lease = gate.exclusive()) { gate.activate("chatgpt-subscription"); }
        bridge = new StubBridge();
        engine = new ChatGptSubscriptionEngine(manager, gate, bridge);
    }

    @Test
    void streamsContentThroughBridge() {
        bridge.events = List.of(
                event(ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent.Type.FIRST_TOKEN, ""),
                event(ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent.Type.CONTENT_DELTA, "Cześć"),
                event(ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent.Type.CONTENT_DELTA, " Jarvis!"),
                completedEvent("stop")
        );

        var chunks = new ArrayList<String>();
        var result = engine.streamChat(brain, List.of(ModelMessage.user("hello")),
                List.of(), Map.of(), AIJobType.CHAT, event -> {
                    if (event.type() == ModelStreamEvent.Type.CONTENT) chunks.add(event.text());
                });

        assertThat(chunks).containsExactly("Cześć", " Jarvis!");
        assertThat(result.content()).isEqualTo("Cześć Jarvis!");
        assertThat(result.finishReason()).isEqualTo("stop");
    }

    @Test
    void translatesSystemMessagesToInstructions() {
        bridge.events = List.of(
                event(ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent.Type.CONTENT_DELTA, "ok"),
                completedEvent("stop")
        );

        engine.streamChat(brain, List.of(
                        ModelMessage.system("You are JARVIS"),
                        ModelMessage.system("Be helpful"),
                        ModelMessage.user("hello")),
                List.of(), Map.of(), AIJobType.CHAT, event -> {});

        assertThat(bridge.lastInstructions).isEqualTo("You are JARVIS\n\nBe helpful");
        assertThat(bridge.lastInput).noneMatch(item -> "system".equals(item.get("role")));
    }

    @Test
    void translatesToolCallsRoundTrip() {
        bridge.events = List.of(
                event(ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent.Type.TOOL_ARGUMENTS_DELTA,
                        "{\"day\":\"2026-12-26\"}", "call_1", "calendar__events"),
                toolCompleteEvent("call_1", "calendar__events"),
                completedEventWithTools("tool_calls",
                        List.of(new ModelToolCall("call_1", "calendar__events",
                                Map.of("day", "2026-12-26"))))
        );

        var result = engine.toolChat(brain, List.of(ModelMessage.user("Sprawdź kalendarz")),
                List.of(new NativeToolDefinition("calendar__events", "Events",
                        Map.of("type", "object"))),
                AIJobType.CHAT);

        assertThat(result.toolCalls()).hasSize(1);
        assertThat(result.toolCalls().getFirst().name()).isEqualTo("calendar__events");
        assertThat(result.toolCalls().getFirst().arguments()).containsEntry("day", "2026-12-26");
        assertThat(bridge.lastTools).isNotEmpty();
    }

    @Test
    void throwsOnBridgeUnavailable() {
        bridge.available = false;
        assertThatThrownBy(() -> engine.chat(brain, "hello"))
                .isInstanceOf(AIProviderException.class)
                .hasMessageContaining("CHATGPT_BRIDGE_UNAVAILABLE");
    }

    @Test
    void throwsOnStreamInterrupted() {
        bridge.events = List.of(
                event(ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent.Type.CONTENT_DELTA, "partial"),
                new ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent(
                        ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent.Type.STREAM_INTERRUPTED,
                        "stream_interrupted", "", "", Map.of())
        );

        assertThatThrownBy(() -> engine.streamChat(brain,
                List.of(ModelMessage.user("test")), List.of(), Map.of(), AIJobType.CHAT, event -> {}))
                .isInstanceOf(AIProviderException.class)
                .hasMessageContaining("CHATGPT_STREAM_INTERRUPTED");
    }

    @Test
    void throwsOnGenerationFailed() {
        bridge.events = List.of(
                new ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent(
                        ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent.Type.FAILED,
                        "subscription_sharing_usage_limit_exceeded", "", "", Map.of())
        );

        assertThatThrownBy(() -> engine.streamChat(brain,
                List.of(ModelMessage.user("test")), List.of(), Map.of(), AIJobType.CHAT, event -> {}))
                .isInstanceOf(AIProviderException.class)
                .hasMessageContaining("subscription_sharing_usage_limit_exceeded");
    }

    @Test
    void throwsOnMissingCompletedEvent() {
        bridge.events = List.of(
                event(ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent.Type.CONTENT_DELTA, "partial")
        );

        assertThatThrownBy(() -> engine.streamChat(brain,
                List.of(ModelMessage.user("test")), List.of(), Map.of(), AIJobType.CHAT, event -> {}))
                .isInstanceOf(AIProviderException.class)
                .hasMessageContaining("INCOMPLETE_GENERATION");
    }

    @Test
    void staleConfigurationNeverCallsBridge() {
        bridge.events = List.of(
                event(ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent.Type.CONTENT_DELTA, "ok"),
                completedEvent("stop")
        );
        when(manager.selection()).thenReturn(new InferenceControl.Selection(
                "config-1", "chatgpt-subscription", "other-model", Map.of()));

        assertThatThrownBy(() -> engine.chat(brain, "x"))
                .hasMessageContaining("STALE_CONFIGURATION");
        assertThat(bridge.called).isFalse();
    }

    @Test
    void inputTranslationHandlesImages() {
        var image = new ImageAttachment("test.png", "iVBOR");
        var messages = List.of(
                ModelMessage.system("Be JARVIS"),
                ModelMessage.user("What is this?", List.of(image))
        );

        var input = ChatGptSubscriptionEngine.translateInput(messages);
        assertThat(input).hasSize(1);
        var userItem = input.getFirst();
        assertThat(userItem.get("role")).isEqualTo("user");
        assertThat(userItem.get("content")).isInstanceOf(List.class);
        @SuppressWarnings("unchecked")
        var parts = (List<Map<String, Object>>) userItem.get("content");
        assertThat(parts).hasSize(2);
        assertThat(parts.get(0).get("type")).isEqualTo("input_text");
        assertThat(parts.get(1).get("type")).isEqualTo("input_image");
    }

    @Test
    void inputTranslationHandlesToolResults() {
        var messages = List.of(
                ModelMessage.assistant("", List.of(new ModelToolCall("call_1", "fn", Map.of("a", "b")))),
                ModelMessage.tool("call_1", "fn", "result data")
        );

        var input = ChatGptSubscriptionEngine.translateInput(messages);
        assertThat(input.stream().anyMatch(i -> "function_call".equals(i.get("type")))).isTrue();
        assertThat(input.stream().anyMatch(i -> "function_call_output".equals(i.get("type")))).isTrue();
    }

    // --- helpers ---

    private static ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent event(
            ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent.Type type, String text) {
        return new ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent(type, text, "", "", Map.of());
    }

    private static ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent event(
            ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent.Type type,
            String text, String itemId, String name) {
        return new ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent(type, text, itemId, name, Map.of());
    }

    private static ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent toolCompleteEvent(
            String callId, String name) {
        return new ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent(
                ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent.Type.TOOL_CALL_COMPLETE,
                "", callId, name, Map.of());
    }

    private static ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent completedEvent(String reason) {
        return new ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent(
                ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent.Type.COMPLETED,
                "", "", "", Map.of("finishReason", reason));
    }

    private static ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent completedEventWithTools(
            String reason, List<ModelToolCall> tools) {
        return new ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent(
                ChatGptSubscriptionBridgeGateway.ChatGptStreamEvent.Type.COMPLETED,
                "", "", "", Map.of("finishReason", reason));
    }

    static class StubBridge implements ChatGptSubscriptionBridgeGateway {
        boolean available = true;
        boolean called = false;
        List<ChatGptStreamEvent> events = List.of();
        List<Map<String, Object>> lastInput;
        List<Map<String, Object>> lastTools;
        String lastInstructions;
        String lastCancelledRequestId;

        @Override public boolean isAvailable() { return available; }
        @Override public String sessionStatus() { return available ? "AUTHENTICATED" : "BRIDGE_UNAVAILABLE"; }

        @Override
        public List<ChatGptModel> listModels(Duration timeout) {
            return List.of(new ChatGptModel("gpt-6-luna", "GPT-6 Luna", List.of("TEXT", "STREAMING")));
        }

        @Override
        public ChatGptStreamResult streamChat(String requestId, String model,
                                               List<Map<String, Object>> input,
                                               List<Map<String, Object>> tools,
                                               String instructions,
                                               Consumer<ChatGptStreamEvent> sink,
                                               Duration timeout) {
            called = true;
            lastInput = input;
            lastTools = tools;
            lastInstructions = instructions;

            List<ModelToolCall> resultTools = new ArrayList<>();
            for (var event : events) {
                sink.accept(event);
                if (event.type() == ChatGptStreamEvent.Type.FAILED
                        || event.type() == ChatGptStreamEvent.Type.STREAM_INTERRUPTED) {
                    break;
                }
                if (event.type() == ChatGptStreamEvent.Type.COMPLETED) {
                    var toolsFromEvent = event.metadata().get("tools");
                    if (toolsFromEvent instanceof List<?> list) {
                        for (var item : list) {
                            if (item instanceof ModelToolCall call) resultTools.add(call);
                        }
                    }
                }
            }

            return new ChatGptStreamResult(
                    "", resultTools, "stop", 100, 50, 200, 1000);
        }

        @Override
        public void cancelGeneration(String requestId) {
            lastCancelledRequestId = requestId;
        }
    }
}

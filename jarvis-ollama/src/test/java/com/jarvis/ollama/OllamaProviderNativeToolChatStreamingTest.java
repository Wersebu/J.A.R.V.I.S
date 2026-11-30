package com.jarvis.ollama;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.common.ai.AIJobType;
import com.jarvis.common.ai.Brain;
import com.jarvis.common.ai.BrainType;
import com.jarvis.common.ai.ModelMessage;
import com.jarvis.common.ai.ModelResponse;
import com.jarvis.common.ai.ModelToolCall;
import com.jarvis.common.ai.NativeToolDefinition;
import com.jarvis.common.ai.ReasoningLevel;
import com.jarvis.common.event.CognitiveEvent;
import com.jarvis.common.event.CognitiveEventBus;
import com.jarvis.common.event.CognitiveEventType;
import com.jarvis.common.model.ActiveModelService;
import com.jarvis.common.model.ModelCapability;
import com.jarvis.common.model.ModelCatalog;
import com.jarvis.common.model.ModelSwitchResult;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regression coverage for the reported production bug: a native-tool-loop turn's "thinking" was a
 * total black box for its entire duration (previously up to the hard-coded 5-minute HTTP timeout,
 * now unbounded) because {@link OllamaProvider#toolChat} sent {@code stream: false} and only ever
 * saw the fully-assembled response once the whole call finished. These tests exercise the
 * streaming NDJSON reader directly against a real (loopback) HTTP server, verifying: thinking
 * chunks are published live as {@link CognitiveEventType#THINKING_TOKEN} events (not just visible
 * in the final {@link ModelResponse}), multi-line tool_calls are captured correctly, and a
 * single-chunk response (content and {@code done:true} on the same line) still works - the
 * existing {@link OllamaProviderToolChatImageForwardingTest} already covers that shape end to end.
 */
class OllamaProviderNativeToolChatStreamingTest {

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test void contentAndReasoningReachTheCallerBeforeHttpGenerationCompletes()throws Exception{
        var received=new java.util.concurrent.CountDownLatch(1);var live=new java.util.concurrent.atomic.AtomicBoolean();
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/api/chat",exchange->{
            exchange.getRequestBody().readAllBytes();exchange.sendResponseHeaders(200,0);
            try(var body=exchange.getResponseBody()){
                body.write(("{\"message\":{\"thinking\":\"reason\"},\"done\":false}\n"
                    +"{\"message\":{\"content\":\"First \"},\"done\":false}\n").getBytes(StandardCharsets.UTF_8));body.flush();
                try{live.set(received.await(3,java.util.concurrent.TimeUnit.SECONDS));}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
                body.write("{\"message\":{\"content\":\"second\"},\"done\":true,\"done_reason\":\"stop\"}\n".getBytes(StandardCharsets.UTF_8));
            }
        });server.start();
        var events=new ArrayList<com.jarvis.common.ai.ModelStreamEvent>();
        var result=newProvider(new RecordingCognitiveEventBus()).streamChat(new Brain(BrainType.FAST,"ollama","gemma4:12b",""),List.of(ModelMessage.user("hello")),List.of(),Map.of(),AIJobType.CHAT,event->{events.add(event);if(event.type()==com.jarvis.common.ai.ModelStreamEvent.Type.CONTENT)received.countDown();});
        assertThat(live).isTrue();assertThat(result.content()).isEqualTo("First second");
        assertThat(events.stream().filter(e->e.type()==com.jarvis.common.ai.ModelStreamEvent.Type.CONTENT).map(com.jarvis.common.ai.ModelStreamEvent::text)).containsExactly("First ","second");
        assertThat(events.stream().filter(e->e.type()==com.jarvis.common.ai.ModelStreamEvent.Type.REASONING).map(com.jarvis.common.ai.ModelStreamEvent::text)).containsExactly("reason");
    }
    @Test void toolFramesAccumulateWithoutReplacingPreviousCalls()throws IOException{
        startServer("{\"message\":{\"tool_calls\":[{\"function\":{\"index\":0,\"name\":\"weather__get\",\"arguments\":{\"location\":\"Warsaw\"}}}]},\"done\":false}\n"
            +"{\"message\":{\"tool_calls\":[{\"function\":{\"index\":1,\"name\":\"web__search_web\",\"arguments\":{\"query\":\"BTC\"}}}]},\"done\":false}\n"
            +"{\"done\":true,\"done_reason\":\"stop\"}\n");
        var provider=newProvider(new RecordingCognitiveEventBus());var result=provider.toolChat(new Brain(BrainType.FAST,"ollama","gemma4:12b",""),List.of(ModelMessage.user("weather and BTC")),List.of(),AIJobType.MAIN_MODEL);
        assertThat(result.toolCalls()).extracting(ModelToolCall::name).containsExactly("weather__get","web__search_web");assertThat(result.content()).isEmpty();
    }

    @Test
    void thinkingChunksArePublishedLiveDuringANativeToolCallTurn() throws IOException {
        RecordingCognitiveEventBus events = new RecordingCognitiveEventBus();
        startServer(String.join("\n",
                "{\"message\":{\"role\":\"assistant\",\"content\":\"\",\"thinking\":\"Let me check the file\"},\"done\":false}",
                "{\"message\":{\"role\":\"assistant\",\"content\":\"\",\"thinking\":\" before deciding.\"},\"done\":false}",
                "{\"message\":{\"role\":\"assistant\",\"content\":\"\",\"tool_calls\":[{\"id\":\"call_1\",\"type\":\"function\","
                        + "\"function\":{\"name\":\"coding__file_list\",\"arguments\":{\"path\":\".\"}}}]},\"done\":false}",
                "{\"done\":true,\"done_reason\":\"tool_calls\",\"prompt_eval_count\":120,\"eval_count\":18}"
        ) + "\n");

        OllamaProvider provider = newProvider(events);
        Brain brain = new Brain(BrainType.FAST, "ollama", "gemma4:12b", "stub", "", 0L, ReasoningLevel.LOW);

        ModelResponse response = provider.toolChat(brain,
                List.of(ModelMessage.system("You are J.A.R.V.I.S."), ModelMessage.user("list files")),
                List.<NativeToolDefinition>of(), AIJobType.MAIN_MODEL);

        assertThat(response.thinking()).isEqualTo("Let me check the file before deciding.");
        assertThat(response.content()).isEmpty();
        assertThat(response.toolCalls()).hasSize(1);
        assertThat(response.toolCalls().getFirst().name()).isEqualTo("coding__file_list");
        assertThat(response.toolCalls().getFirst().arguments()).containsEntry("path", ".");
        assertThat(response.usage().promptTokens()).isEqualTo(120);
        assertThat(response.usage().completionTokens()).isEqualTo(18);
        assertThat(events.messagesFor(CognitiveEventType.TOKEN_USAGE)).hasSize(1);

        // The whole point: thinking must arrive as separate, live events - not one dump at the end.
        List<String> thinkingChunks = events.messagesFor(CognitiveEventType.THINKING_TOKEN);
        assertThat(thinkingChunks).containsExactly("Let me check the file", " before deciding.");
        assertThat(events.messagesFor(CognitiveEventType.THINKING_STARTED)).hasSize(1);
        assertThat(events.messagesFor(CognitiveEventType.THINKING_FINISHED)).hasSize(1);
    }

    @Test
    void streamEndingWithoutADoneMarkerFailsInsteadOfReturningATruncatedAnswer() throws IOException {
        startServer("{\"message\":{\"role\":\"assistant\",\"content\":\"\",\"thinking\":\"still going\"},\"done\":false}\n");

        OllamaProvider provider = newProvider(new RecordingCognitiveEventBus());
        Brain brain = new Brain(BrainType.FAST, "ollama", "gemma4:12b", "stub", "", 0L, ReasoningLevel.LOW);

        org.junit.jupiter.api.function.Executable call = () -> provider.toolChat(brain,
                List.of(ModelMessage.user("hi")), List.<NativeToolDefinition>of(), AIJobType.MAIN_MODEL);

        org.junit.jupiter.api.Assertions.assertThrows(OllamaException.class, call);
    }

    // Regression: a model with no repeat_penalty (or a mismatched thinking parser) can settle into
    // repeating the exact same short "thinking" chunk forever. With the hard tool-loop timeout
    // removed, nothing else would ever interrupt that generation - reported in production as a
    // "Thinking" panel filling up with dozens of identical "<|channel|>thought" lines and the model
    // still not done after 80+ seconds.
    @Test
    void repeatedIdenticalThinkingChunksAbortAsADegenerateLoopInsteadOfRunningForever() throws IOException {
        StringBuilder ndjson = new StringBuilder();
        for (int i = 0; i < 15; i++) {
            ndjson.append("{\"message\":{\"role\":\"assistant\",\"content\":\"\",\"thinking\":\"<|channel|>thought\"},\"done\":false}\n");
        }
        startServer(ndjson.toString());

        OllamaProvider provider = newProvider(new RecordingCognitiveEventBus());
        Brain brain = new Brain(BrainType.FAST, "ollama", "gemma4:12b", "stub", "", 0L, ReasoningLevel.LOW);

        org.junit.jupiter.api.function.Executable call = () -> provider.toolChat(brain,
                List.of(ModelMessage.user("kontynuuj")), List.<NativeToolDefinition>of(), AIJobType.MAIN_MODEL);

        OllamaException error = org.junit.jupiter.api.Assertions.assertThrows(OllamaException.class, call);
        assertThat(error.getMessage()).contains("<|channel|>thought").contains("degenerate");
    }

    @Test
    void nativeStreamingApiEmitsContentDeltasBeforeReturningAndSeparatesTechnicalCalls() throws IOException {
        startServer("{\"message\":{\"content\":\"first \"},\"done\":false}\n"
                +"{\"message\":{\"content\":\"second\"},\"done\":false}\n"
                +"{\"done\":true,\"done_reason\":\"stop\",\"prompt_eval_count\":7,\"eval_count\":3}\n");
        var provider=newProvider(new RecordingCognitiveEventBus());var events=new ArrayList<com.jarvis.common.ai.ModelStreamEvent>();
        var response=provider.streamChat(new Brain(BrainType.FAST,"ollama","gemma4:12b",""),List.of(ModelMessage.user("hi")),List.of(),Map.of(),AIJobType.MAIN_MODEL,events::add);
        assertThat(provider.supportsStreamingChat()).isTrue();assertThat(response.content()).isEqualTo("first second");
        assertThat(events.stream().filter(e->e.type()==com.jarvis.common.ai.ModelStreamEvent.Type.CONTENT).map(com.jarvis.common.ai.ModelStreamEvent::text)).containsExactly("first ","second");
        assertThat(events.stream().filter(e->e.type()==com.jarvis.common.ai.ModelStreamEvent.Type.FIRST_TOKEN).count()).isEqualTo(1);
    }
    @Test
    void streamedProviderErrorKeepsTheActualCauseInsteadOfEmptyCompletionError() throws IOException {
        startServer("{\"error\":\"Invalid response grammar\"}\n");var provider=newProvider(new RecordingCognitiveEventBus());
        org.assertj.core.api.Assertions.assertThatThrownBy(()->provider.streamChat(new Brain(BrainType.FAST,"ollama","gemma4:12b",""),List.of(ModelMessage.user("hi")),List.of(),Map.of(),AIJobType.MAIN_MODEL,event->{})).isInstanceOf(OllamaException.class).hasMessageContaining("Invalid response grammar");
    }

    private void startServer(String ndjsonBody) throws IOException {
        byte[] response = ndjsonBody.getBytes(StandardCharsets.UTF_8);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/chat", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("Content-Type", "application/x-ndjson");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
    }

    private OllamaProvider newProvider(CognitiveEventBus eventBus) {
        return new OllamaProvider(
                HttpClient.newHttpClient(),
                new ObjectMapper(),
                new OllamaProperties(baseUrl(), "gemma4:12b", "-1m", true, Set.of()),
                eventBus,
                new OllamaRequestCoordinator(true, eventBus),
                new ModelWarmupRegistry(new ModelStartupProperties()),
                new ContextBudgetService(new AiContextProperties(0, 0, 0)),
                new QwenThinkingBudgetProperties(),
                new StubActiveModelService()
        );
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static final class StubActiveModelService implements ActiveModelService {

        @Override
        public String activeModel() {
            return "gemma4:12b";
        }

        @Override
        public Set<ModelCapability> activeModelCapabilities() {
            return Set.of(ModelCapability.TOOLS);
        }

        @Override
        public ModelCatalog catalog() {
            return new ModelCatalog(List.of(), activeModel(), true, null);
        }

        @Override
        public ModelSwitchResult switchTo(String requestedModel) {
            return ModelSwitchResult.rejected(activeModel(), "not supported in test");
        }
    }

    private static final class RecordingCognitiveEventBus implements CognitiveEventBus {

        private final List<CognitiveEventType> types = new ArrayList<>();
        private final List<String> messages = new ArrayList<>();

        @Override
        public void startRequest(String requestId, String conversationId, Consumer<CognitiveEvent> sink) {
        }

        @Override
        public void finishRequest() {
        }

        @Override
        public void updateBrain(BrainType brain, String model) {
        }

        @Override
        public void publish(CognitiveEventType event, String status, String message, String nodeId, Map<String, Object> metadata) {
            types.add(event);
            messages.add(message);
        }

        List<String> messagesFor(CognitiveEventType type) {
            List<String> matches = new ArrayList<>();
            for (int i = 0; i < types.size(); i++) {
                if (types.get(i) == type) {
                    matches.add(messages.get(i));
                }
            }
            return matches;
        }
    }
}

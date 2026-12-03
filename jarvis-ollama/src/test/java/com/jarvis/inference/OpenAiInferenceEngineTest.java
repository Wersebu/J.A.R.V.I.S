package com.jarvis.inference;

import com.fasterxml.jackson.databind.*;
import com.jarvis.common.ai.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import java.net.*;
import java.net.http.HttpClient;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class OpenAiInferenceEngineTest {
    HttpServer server;OpenAiInferenceEngine engine;InferenceEngineManager manager;
    AtomicReference<JsonNode> request=new AtomicReference<>();AtomicReference<String> authorization=new AtomicReference<>();
    String response="data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Gotowe\"},\"finish_reason\":\"stop\"}]}\n\ndata: {\"choices\":[],\"usage\":{\"prompt_tokens\":30,\"completion_tokens\":5,\"total_tokens\":35}}\n\ndata: [DONE]\n\n";
    int status=200;
    Brain brain=new Brain(BrainType.FAST,"openai","gpt-test","","",0,ReasoningLevel.MEDIUM,"config");
    @BeforeEach void setup()throws Exception{
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/chat/completions",exchange->{
            request.set(new ObjectMapper().readTree(exchange.getRequestBody()));authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] bytes=response.getBytes(java.nio.charset.StandardCharsets.UTF_8);exchange.sendResponseHeaders(status,bytes.length);exchange.getResponseBody().write(bytes);exchange.close();
        });server.start();
        manager=mock(InferenceEngineManager.class);when(manager.openAiKey()).thenReturn("sk-test-secret");
        when(manager.selection()).thenReturn(new InferenceControl.Selection("config","openai","gpt-test",Map.of("contextSize",65536,"maxOutputTokens",8192)));
        var gate=new EngineAccessGate();try(var lease=gate.exclusive()){gate.activate("openai");}
        engine=new OpenAiInferenceEngine(new ObjectMapper(),manager,gate,HttpClient.newHttpClient(),URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/v1/chat/completions"));
    }
    @AfterEach void close(){if(server!=null)server.stop(0);}
    @Test void streamsAndAuthenticatesWithoutSendingLocalRunnerSettings(){
        var chunks=new ArrayList<String>();
        var result=engine.streamChat(brain,List.of(ModelMessage.user("hello")),List.of(),Map.of(),AIJobType.CHAT,event->{if(event.type()==ModelStreamEvent.Type.CONTENT)chunks.add(event.text());});
        assertThat(chunks).containsExactly("Gotowe");assertThat(result.usage().promptTokens()).isEqualTo(30);
        assertThat(authorization.get()).isEqualTo("Bearer sk-test-secret");
        assertThat(request.get().path("max_completion_tokens").asInt()).isEqualTo(8192);
        assertThat(request.get().has("max_tokens")).isFalse();assertThat(request.get().toString()).doesNotContain("sk-test-secret","gpuLayers");
    }
    @Test void preservesToolCallsAndToolResults(){
        response="data: {\"choices\":[{\"index\":0,\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"function\":{\"name\":\"calendar__events\",\"arguments\":\"{\\\"day\\\":\\\"2026-12-26\\\"}\"}}]},\"finish_reason\":\"tool_calls\"}]}\n\ndata: [DONE]\n\n";
        var result=engine.toolChat(brain,List.of(ModelMessage.user("Sprawdź kalendarz")),List.of(new NativeToolDefinition("calendar__events","Events",Map.of("type","object"))),AIJobType.CHAT);
        assertThat(result.toolCalls().getFirst().arguments()).containsEntry("day","2026-12-26");
        assertThat(request.get().path("tools").get(0).path("function").path("name").asText()).isEqualTo("calendar__events");
        engine.toolChat(brain,List.of(ModelMessage.assistant("",result.toolCalls()),ModelMessage.tool("call_1","calendar__events","events")),List.of(),AIJobType.CHAT);
        assertThat(request.get().path("messages").get(1).path("tool_call_id").asText()).isEqualTo("call_1");
    }
    @Test void authAndQuotaErrorsNeverEchoTheResponseBody(){
        status=401;response="sk-test-secret private error";
        assertThatThrownBy(()->engine.chat(brain,"private prompt")).hasMessageContaining("OPENAI_HTTP_401").hasMessageNotContaining("sk-test-secret");
        status=429;assertThatThrownBy(()->engine.chat(brain,"x")).hasMessageContaining("OPENAI_HTTP_429");
    }
    @Test void staleConfigurationNeverSendsRequest(){
        var stale=new Brain(BrainType.FAST,"openai","other-model","");
        assertThatThrownBy(()->engine.chat(stale,"x")).hasMessageContaining("STALE_CONFIGURATION");assertThat(request.get()).isNull();
    }
    @Test void schemaIsSentToOpenAi(){
        engine.streamChat(brain,List.of(ModelMessage.user("route")),List.of(),Map.of("type","object"),AIJobType.CHAT,event->{});
        assertThat(request.get().path("response_format").path("type").asText()).isEqualTo("json_schema");
    }
}

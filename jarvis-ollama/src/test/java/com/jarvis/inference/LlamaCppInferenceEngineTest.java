package com.jarvis.inference;
import com.fasterxml.jackson.databind.*;
import com.jarvis.common.ai.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
/** Real local HTTP, synthetic backend frames. No actual llama.cpp model is executed. */
class LlamaCppInferenceEngineTest {
 HttpServer server;LlamaCppInferenceEngine engine;InferenceEngineManager manager;AtomicReference<JsonNode> request=new AtomicReference<>();AtomicInteger calls=new AtomicInteger();String response;Brain brain;int status=200;
 @BeforeEach void setup()throws Exception{
  response="data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"hello\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n";
  server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.createContext("/v1/chat/completions",e->{calls.incrementAndGet();request.set(new ObjectMapper().readTree(e.getRequestBody()));byte[] data=response.getBytes(java.nio.charset.StandardCharsets.UTF_8);e.getResponseHeaders().add("Content-Type","text/event-stream");e.sendResponseHeaders(status,data.length);e.getResponseBody().write(data);e.close();});server.start();
  var properties=new InferenceProperties(Path.of("unused"),Path.of("unused"),Path.of("unused"),server.getAddress().getPort(),true);manager=mock(InferenceEngineManager.class);when(manager.selection()).thenReturn(new InferenceControl.Selection("config-1","llamacpp","m.gguf",Map.of("timeoutSeconds",2,"temperature",0.2,"gpuLayers",0,"contextSize",4096)));
  var gate=new EngineAccessGate();try(var x=gate.exclusive()){gate.activate("llamacpp");}engine=new LlamaCppInferenceEngine(new ObjectMapper(),properties,manager,gate);brain=new Brain(BrainType.FAST,"llamacpp","m.gguf","","",0,ReasoningLevel.LOW,"config-1");
 }
 @AfterEach void close(){server.stop(0);}
 @Test void contentAndReasoningReachCallerBeforeServerCompletes()throws Exception{
  var received=new java.util.concurrent.CountDownLatch(1);var live=new AtomicBoolean();
  server.removeContext("/v1/chat/completions");server.createContext("/v1/chat/completions",e->{
   e.getRequestBody().readAllBytes();e.getResponseHeaders().add("Content-Type","text/event-stream");e.sendResponseHeaders(200,0);
   try(var body=e.getResponseBody()){
    body.write(("data: {\"choices\":[{\"index\":0,\"delta\":{\"reasoning_content\":\"reason\"}}]}\n\n"
     +"data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"First \"}}]}\n\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));body.flush();
    try{live.set(received.await(1,java.util.concurrent.TimeUnit.SECONDS));}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
    body.write("data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"second\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
   }
  });
  var events=new ArrayList<ModelStreamEvent>();var result=engine.streamChat(brain,List.of(ModelMessage.user("hello")),List.of(),Map.of(),AIJobType.CHAT,e->{events.add(e);if(e.type()==ModelStreamEvent.Type.CONTENT)received.countDown();});
  assertThat(live).isTrue();assertThat(result.content()).isEqualTo("First second");
  assertThat(events.stream().filter(e->e.type()==ModelStreamEvent.Type.CONTENT).map(ModelStreamEvent::text)).containsExactly("First ","second");
  assertThat(events.stream().filter(e->e.type()==ModelStreamEvent.Type.REASONING).map(ModelStreamEvent::text)).containsExactly("reason");
 }
 @Test void aggregateStreamsTextWithoutRequiringStructuredOutputOrSyntheticTools()throws Exception{
  response="data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Verified \"}}]}\n\ndata: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"result\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n";
  doAnswer(i->{assertThat((Map<?,?>)i.getArgument(2)).isEmpty();assertThat((List<?>)i.getArgument(1)).isEmpty();return null;}).when(manager).validateCapabilities(anyList(),anyList(),anyMap());
  var visible=new ArrayList<String>();var result=VisibleModelStream.generate(engine,brain,List.of(ModelMessage.user("Aggregate facts")),AIJobType.CHAT,visible::add,m->{},false);
  assertThat(result.content()).isEqualTo("Verified result");assertThat(result.hasToolCalls()).isFalse();assertThat(visible).containsExactly("Verified ","result");assertThat(request.get().has("response_format")).isFalse();assertThat(request.get().has("tools")).isFalse();assertThat(calls).hasValue(1);
 }
 @Test void normalizesResponseAndSendsOnlyGenerationParameters(){var result=engine.toolChat(brain,List.of(ModelMessage.system("sys"),ModelMessage.user("user")),List.of(),AIJobType.CHAT);assertThat(result.content()).isEqualTo("hello");assertThat(request.get().has("gpuLayers")).isFalse();assertThat(request.get().path("temperature").asDouble()).isEqualTo(.2);assertThat(request.get().path("messages").size()).isEqualTo(2);assertThat(calls).hasValue(1);}
 @Test void preservesNativeToolHistoryAndSchema(){var tool=new ModelToolCall("call-id","search",Map.of("q","test"));engine.streamChat(brain,List.of(ModelMessage.assistant("",List.of(tool)),ModelMessage.tool("call-id","search","result")),List.of(new NativeToolDefinition("search","",Map.of("type","object"))),Map.of("type","object"),AIJobType.CHAT,e->{});assertThat(request.get().path("messages").get(1).path("tool_call_id").asText()).isEqualTo("call-id");assertThat(request.get().path("response_format").path("type").asText()).isEqualTo("json_schema");assertThat(request.get().path("messages").get(0).path("tool_calls").get(0).path("function").path("arguments").isTextual()).isTrue();}
 @Test void stalePinnedConfigurationNeverCallsBackend(){var stale=new Brain(BrainType.FAST,"llamacpp","m.gguf","","",0,ReasoningLevel.LOW,"old-config");assertThatThrownBy(()->engine.chat(stale,"x")).hasMessageContaining("STALE_CONFIGURATION");assertThat(calls).hasValue(0);}
 @Test void incompleteStreamIsNotRetried(){response="data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"partial\"}}]}\n\n";assertThatThrownBy(()->engine.chat(brain,"x")).hasMessageContaining("INCOMPLETE_GENERATION");assertThat(calls).hasValue(1);}
 @Test void capabilityErrorPreventsHttp(){doThrow(new AIProviderException("CAPABILITY_REQUIRED: TOOLS")).when(manager).validateCapabilities(anyList(),anyList(),anyMap());assertThatThrownBy(()->engine.toolChat(brain,List.of(),List.of(new NativeToolDefinition("x","",Map.of())),AIJobType.CHAT)).hasMessageContaining("CAPABILITY_REQUIRED");assertThat(calls).hasValue(0);}
 @Test void perSlotOverflowIsRejectedBeforeHttp(){when(manager.selection()).thenReturn(new InferenceControl.Selection("config-1","llamacpp","m.gguf",Map.of("contextSize",24576,"parallelSlots",3,"maxOutputTokens",1024)));assertThatThrownBy(()->engine.chat(brain,"x".repeat(24000))).hasMessageContaining("CONTEXT_BUDGET_EXCEEDED");assertThat(calls).hasValue(0);}
 @Test void forwardsVisionImageWithoutEmbeddingBase64InText(){String png="iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aQ2sAAAAASUVORK5CYII=";engine.streamChat(brain,List.of(ModelMessage.user("Identify object and color",List.of(new ImageAttachment(png,"image.png")))),List.of(),Map.of(),AIJobType.CHAT,e->{});assertThat(request.get().path("messages").get(0).path("content").get(0).path("image_url").path("url").asText()).isEqualTo("data:image/png;base64,"+png);assertThat(request.get().path("messages").get(0).path("content").get(1).path("text").asText()).isEqualTo("Identify object and color");}
 @Test void preservesReasoningSeparatelyFromVisibleContent(){response="data: {\"choices\":[{\"index\":0,\"delta\":{\"reasoning_content\":\"private reasoning\"}}]}\n\ndata: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"visible answer\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n";var result=engine.toolChat(brain,List.of(ModelMessage.user("question")),List.of(),AIJobType.CHAT);assertThat(result.content()).isEqualTo("visible answer");assertThat(result.thinking()).isEqualTo("private reasoning");}
 @Test void backendErrorDetailsAreBoundedAndDoNotEchoPromptOrCredentials()throws Exception{
  String body="{\"error\":{\"code\":\"context_exceeded\",\"type\":\"invalid_request_error\",\"n_ctx\":8192,\"message\":\"context overflow; SECRET_TOKEN prompt data\"}}";
  String safe=LlamaCppInferenceEngine.safeBackendError(new java.io.ByteArrayInputStream(body.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
  assertThat(safe).contains("context_exceeded","8192","CONTEXT_LIMIT").doesNotContain("SECRET_TOKEN","prompt data");
  assertThat(LlamaCppInferenceEngine.safeBackendError(new java.io.ByteArrayInputStream("SECRET RAW HTML".getBytes()))).doesNotContain("SECRET");
 }
 @Test void httpErrorRetainsSafeContextDetailsAndNeverEchoesRequestBody(){
  status=400;response="{\"error\":{\"code\":400,\"type\":\"exceed_context_size_error\",\"n_ctx\":8192,\"message\":\"context overflow: SECRET_REQUEST\"}}";
  assertThatThrownBy(()->engine.chat(brain,"private current request")).hasMessageContaining("BACKEND_HTTP_400").hasMessageContaining("8192").hasMessageNotContaining("SECRET_REQUEST");assertThat(calls).hasValue(1);
 }
 @Test void sendsAdaptiveOutputLimitAndRestoresConfiguredLimitForNextRequest(){
  when(manager.selection()).thenReturn(new InferenceControl.Selection("config-1","llamacpp","m.gguf",Map.of("contextSize",24576,"parallelSlots",3,"maxOutputTokens",2048)));when(manager.contextPerRequest(any())).thenReturn(8192);
  org.springframework.beans.factory.ObjectProvider<InferenceControl> controls=mock(org.springframework.beans.factory.ObjectProvider.class);when(controls.getIfAvailable()).thenReturn(manager);
  var budgets=new com.jarvis.ollama.ContextBudgetService(new com.jarvis.ollama.AiContextProperties(24576,2048,0),new com.jarvis.ollama.InferenceProfileRegistry(new org.springframework.mock.env.MockEnvironment()),null);budgets.engines(controls);engine.budgets(budgets);
  var messages=List.of(ModelMessage.system("i".repeat(9919)+"s".repeat(8237)+"g".repeat(128)),ModelMessage.system("p".repeat(247)),ModelMessage.user("yo"),ModelMessage.system("e".repeat(181)));
  var tool=new NativeToolDefinition("conversation__answer","Deliver the final answer only",Map.of("type","object","properties",Map.of("answer",Map.of("type","string")),"required",List.of("answer"),"additionalProperties",false));
  assertThat(engine.toolChat(brain,messages,List.of(tool),AIJobType.CHAT).content()).isEqualTo("hello");assertThat(request.get().path("max_tokens").asInt()).isEqualTo(1240);assertThat(request.get().path("messages").get(0).path("content").asText()).startsWith(messages.getFirst().content());
  engine.chat(brain,"Next message");assertThat(request.get().path("max_tokens").asInt()).isEqualTo(2048);assertThat(calls).hasValue(2);
 }
 @Test void continuingSseCanOutliveTheConfiguredIdleTimeout()throws Exception{
  when(manager.selection()).thenReturn(new InferenceControl.Selection("config-1","llamacpp","m.gguf",Map.of("timeoutSeconds",2,"contextSize",4096)));
  server.removeContext("/v1/chat/completions");server.createContext("/v1/chat/completions",e->{
   e.getRequestBody().readAllBytes();e.getResponseHeaders().add("Content-Type","text/event-stream");e.sendResponseHeaders(200,0);
   try(var body=e.getResponseBody()){
    byte[] chunk="data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"part \"}}]}\n\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    for(int i=0;i<5;i++){
     body.write(chunk);body.flush();
     try{Thread.sleep(500);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();return;}
    }
    body.write(response.getBytes(java.nio.charset.StandardCharsets.UTF_8));
   }
  });
  assertThat(engine.toolChat(brain,List.of(ModelMessage.user("Keep streaming")),List.of(),AIJobType.CHAT).content()).isEqualTo("part ".repeat(5)+"hello");
 }
 @Test void aStalledBodyTimesOutAndTheNextRequestCanUseTheSlot()throws Exception{
  when(manager.selection()).thenReturn(new InferenceControl.Selection("config-1","llamacpp","m.gguf",Map.of("timeoutSeconds",2,"contextSize",4096)));
  var release=new java.util.concurrent.CountDownLatch(1);
  server.removeContext("/v1/chat/completions");server.createContext("/v1/chat/completions",e->{
   e.getRequestBody().readAllBytes();e.getResponseHeaders().add("Content-Type","text/event-stream");e.sendResponseHeaders(200,0);
   try(var body=e.getResponseBody()){
    if(calls.incrementAndGet()==1){
     body.write("data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"partial\"}}]}\n\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));body.flush();
     try{release.await(6,java.util.concurrent.TimeUnit.SECONDS);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
    }else{
     body.write(response.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
   }
  });
  var visible=new ArrayList<String>();
  try{
   assertThatThrownBy(()->engine.streamChat(brain,List.of(ModelMessage.user("hello")),List.of(),Map.of(),AIJobType.CHAT,event->{
    if(event.type()==ModelStreamEvent.Type.CONTENT)visible.add(event.text());
   })).hasMessageContaining("INFERENCE_STREAM_IDLE_TIMEOUT");
   assertThat(visible).containsExactly("partial");assertThat(calls).hasValue(1);
  }finally{release.countDown();}
  assertThat(engine.toolChat(brain,List.of(ModelMessage.user("Next")),List.of(),AIJobType.CHAT).content()).isEqualTo("hello");assertThat(calls).hasValue(2);
 }
 @Test void sseFailureAfterReasoningIsCorrelatedAndNeverRetried()throws Exception{
  String privateRequest="PRIVATE REQUEST CONTENT abcdefghijklmnop";
  response="data: {\"choices\":[{\"index\":0,\"delta\":{\"reasoning_content\":\"hidden reasoning\"}}]}\n\n"+"data: "+new ObjectMapper().writeValueAsString(Map.of("error",Map.of("message","Failed to parse Harmony tool call conversation__answer: "+privateRequest,"type","server_error","code",500)))+"\n\n";
  var logger=(ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(LlamaCppInferenceEngine.class);var appender=new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();appender.start();logger.addAppender(appender);
  var id=java.util.UUID.randomUUID();com.jarvis.common.diagnostics.InferenceDiagnosticsContext.bind(new com.jarvis.common.diagnostics.InferenceDiagnostics(id,"conversation"));
  try{
   assertThatThrownBy(()->InferenceProfileContext.call("main-conversation",()->engine.toolChat(brain,List.of(ModelMessage.user(privateRequest)),List.of(),AIJobType.CHAT))).isInstanceOf(LlamaBackendError.class).hasMessageContaining("TOOL_PROTOCOL_ERROR").hasMessageContaining("conversation__answer").hasMessageNotContaining(privateRequest);
   String logged=appender.list.stream().map(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage).collect(java.util.stream.Collectors.joining("\n"));assertThat(logged).contains("LLAMA_SSE_ERROR","requestId="+id,"engine=llamacpp","model=m.gguf","profile=main-conversation","configurationId=config-1","reasoningChunks=1","type=server_error","code=500").doesNotContain(privateRequest,"hidden reasoning");
   assertThat(calls).hasValue(1);verify(manager,never()).metrics(anyLong(),anyLong(),any());
  }finally{logger.detachAppender(appender);appender.stop();com.jarvis.common.diagnostics.InferenceDiagnosticsContext.clear();}
 }
}

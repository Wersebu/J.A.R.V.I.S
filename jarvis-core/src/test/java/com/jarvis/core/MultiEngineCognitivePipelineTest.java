package com.jarvis.core;

import com.jarvis.common.ai.*;
import com.jarvis.common.auth.CurrentUserContext;
import com.jarvis.common.dto.ChatRequest;
import com.jarvis.common.event.*;
import com.jarvis.inference.*;
import com.jarvis.ollama.OllamaProvider;
import com.jarvis.memory.pipeline.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** All production pipeline stages and routing; deterministic provider outputs, no GPU qualification. */
@SpringBootTest(classes=JarvisApplication.class,webEnvironment=SpringBootTest.WebEnvironment.NONE,
 properties={"knowledge.watch=false","jarvis.companion.results.ask-before-delivery=false","jarvis.mcp.enabled=false","jarvis.memory.background.enabled=false",
 "jarvis.memory.autonomous.enabled=false","jarvis.memory.dreaming.enabled=false","jarvis.companion.history.enabled=false",
 "jarvis.diagnostics.conversation-trace.enabled=false"})
class MultiEngineCognitivePipelineTest {
 static final Path ROOT=root();
 static Path root(){try{var root=Files.createTempDirectory("multi-engine-pipeline-");Path base=Path.of("").toAbsolutePath();while(!Files.exists(base.resolve("config/jarvis.md")))base=base.getParent();Files.copy(base.resolve("config/jarvis.md"),root.resolve("identity.md"));return root;}catch(Exception e){throw new RuntimeException(e);}}
 @DynamicPropertySource static void storage(DynamicPropertyRegistry p){
  p.add("jarvis.memory.database-path",()->ROOT.resolve("memory.db").toString());
  p.add("knowledge.root",()->ROOT.resolve("knowledge").toString());
  p.add("knowledge.vault.index-database",()->ROOT.resolve("index.db").toString());
  p.add("jarvis.workspace.root",()->ROOT.resolve("workspaces").toString());
  p.add("jarvis.ai.identity-file",()->"file:"+ROOT.resolve("identity.md"));
  p.add("jarvis.model.active-model-file",()->ROOT.resolve("active-model.txt").toString());
 }
 @Autowired CognitivePipelineExecutor pipeline;
 @Autowired com.jarvis.memory.sqlite.SQLiteConnectionFactory authFixtureDatabase;
 @BeforeEach void provisionAuthenticatedFixture() throws Exception {
  // These pipeline tests enter below HTTP authentication; provision the asserted actor explicitly.
  try(var c=authFixtureDatabase.openConnection();var s=c.prepareStatement("INSERT OR IGNORE INTO users(id,email,password_hash,display_name,role,active,created_at,updated_at,last_login_at) VALUES ('engine-test','engine-test@example.test','fixture-no-login','Simulated pipeline actor','ADMIN',1,'2026-01-01T00:00:00Z','2026-01-01T00:00:00Z','')")){s.executeUpdate();}
 }
 @Autowired CognitiveEventBus bus;
 @Autowired com.jarvis.memory.conversation.DefaultConversationTitleService titleService;
 @AfterEach void awaitTitleJobs()throws Exception{
  var executor=(java.util.concurrent.ExecutorService)org.springframework.test.util.ReflectionTestUtils.getField(titleService,"executor");
  executor.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
 }
 @MockBean InferenceEngineManager manager;
 @MockBean OllamaProvider ollama;
 @MockBean LlamaCppInferenceEngine llama;
 @MockBean java.net.http.HttpClient ollamaHttpClient;
 @BeforeEach void providers(){
  when(manager.contextPerRequest(any())).thenAnswer(i->{InferenceControl.Selection selected=i.getArgument(0);return ((Number)selected.parameters().getOrDefault("contextSize",24576)).intValue()/((Number)selected.parameters().getOrDefault("parallelSlots",1)).intValue();});
  when(ollama.provider()).thenReturn("ollama");when(llama.provider()).thenReturn("llamacpp");
  for(AIProvider provider:List.of(ollama,llama)){
   when(provider.supportsStreamingChat()).thenReturn(true);
   doAnswer(i->{
    Brain brain=i.getArgument(0);assertThat(brain.provider()).isEqualTo(provider.provider());assertThat(brain.configurationId()).isEqualTo(manager.selection().configurationId());
    String json="{\"action\":\"DIRECT\",\"answer\":\"Odpowiedź testowa.\",\"families\":[],\"deliverables\":[]}";
    Consumer<ModelStreamEvent> sink=i.getArgument(5);sink.accept(ModelStreamEvent.content(json));
    return new ModelResponse(json,"",List.of(),"stop",new ModelUsage(30,10,40));
   }).when(provider).streamChat(any(),anyList(),anyList(),anyMap(),any(),any());
   doAnswer(i->{Brain brain=i.getArgument(1);assertThat(brain.provider()).isEqualTo(provider.provider());
    ChatEventSink sink=i.getArgument(5);sink.publish(TokenEvent.create(i.getArgument(0),"{\"type\":\"FINAL_ANSWER\",\"answer\":\"Cześć!\"}"));
    sink.publish(GenerationFinishedEvent.create(i.getArgument(0),1,brain.type(),brain.model(),10,5,null));return null;
   }).when(provider).stream(anyString(),any(),anyString(),any(),anyList(),any());
  }
 }
 PipelineContext request(String message){return request(message,UUID.randomUUID().toString());}
 PipelineContext request(String message,String conversation){String id=UUID.randomUUID().toString();var result=new java.util.concurrent.atomic.AtomicReference<PipelineContext>();CurrentUserContext.runAs("engine-test",()->{
  bus.startRequest(id,conversation,e->{});try{result.set(pipeline.execute(PipelineContext.initial(conversation,id,new ChatRequest(id,message),null,null)));}finally{bus.finishRequest();}
 });try{awaitTitleJobs();}catch(Exception failure){throw new IllegalStateException("Title job did not finish",failure);}return result.get();}
 @Test void completePipelineRoutesBothDirectionsAndNeverGeneratesWithInactiveProvider(){
  for(String engine:List.of("ollama","llamacpp","ollama")){
   when(manager.selection()).thenReturn(new InferenceControl.Selection(UUID.randomUUID().toString(),engine,engine.equals("ollama")?"ollama-model":"vision.gguf",Map.of("contextSize",24576,"parallelSlots",3,"declaredCapabilities",List.of("STRUCTURED_OUTPUT","TOOLS"))));
   clearInvocations(ollama,llama);
   assertThat(request("Wyjaśnij krótko czym jest algorytm.").response()).isEqualTo("Odpowiedź testowa.");
   AIProvider active=engine.equals("ollama")?ollama:llama,inactive=engine.equals("ollama")?llama:ollama;
   verify(active,times(2)).streamChat(any(),anyList(),anyList(),anyMap(),any(),any());
   verify(inactive,never()).streamChat(any(),anyList(),anyList(),anyMap(),any(),any());
   verify(inactive,never()).toolChat(any(),anyList(),anyList(),eq(AIJobType.MAIN_MODEL));
   assertThat(InferenceSelectionContext.current()).isNull();
  }
 }
 @Test void polishAndEnglishUseSemanticRoutingWithProductionIdentity(){
  for(String engine:List.of("ollama","llamacpp"))for(String message:List.of("test","Cześć","Explain recursion","Wyjaśnij pojęcie algorytmu")){
   when(manager.selection()).thenReturn(new InferenceControl.Selection("conversation",engine,"vision.gguf",Map.of("contextSize",24576,"parallelSlots",3,"declaredCapabilities",List.of("STRUCTURED_OUTPUT","TOOLS"))));
   assertThat(request(message).response()).isEqualTo("Odpowiedź testowa.");
  }
 }
 @Test void invalidSemanticDecisionFallsBackWithoutExecutableTools(){
  when(manager.selection()).thenReturn(new InferenceControl.Selection("fallback","ollama","model",Map.of()));
  doAnswer(i->{
   List<ModelMessage> input=i.getArgument(1);boolean answer=input.stream().anyMatch(m->m.content().contains("Request interpretation failed"));
   String json=answer?"{\"action\":\"DIRECT\",\"answer\":\"Nie wykonano operacji.\"}":"{\"action\":\"DIRECT\",\"answer\":\"unverified\",\"families\":[\"unknown\"]}";
   assertThat((List<?>)i.getArgument(2)).isEmpty();Consumer<ModelStreamEvent> sink=i.getArgument(5);sink.accept(ModelStreamEvent.content(json));
   return new ModelResponse(json,"",List.of(),"stop",new ModelUsage(30,10,40));
  }).when(ollama).streamChat(any(),anyList(),anyList(),anyMap(),any(),any());
  when(ollama.toolChat(any(),anyList(),anyList(),any())).thenReturn(new ModelResponse("invalid","",List.of(),"stop",new ModelUsage(1,1,2)));
  var result=request("Sprawdź pocztę");assertThat(result.response()).isEqualTo("Nie wykonano operacji.");assertThat(result.metadata()).containsEntry("semanticClassificationFailed",true).containsEntry("mainModelAction","FINAL_ANSWER");
 }
 @Test void llamaWithoutStructuredOutputStreamsPlainAnswerWithoutSyntheticTool(){
  when(manager.selection()).thenReturn(new InferenceControl.Selection("native","llamacpp","vision.gguf",Map.of("contextSize",24576,"parallelSlots",3,"declaredCapabilities",List.of("TOOLS","REASONING"))));
  doAnswer(i->{List<NativeToolDefinition> offered=i.getArgument(2);assertThat(offered).hasSize(1);String name=offered.getFirst().name();
   if(name.equals("conversation__title"))return new ModelResponse("Powitanie","",List.of(),"stop",new ModelUsage(1,1,2));
   Map<String,Object> args=name.equals("orchestration__decide")?Map.of("action","DIRECT","answer","","families",List.of(),"deliverables",List.of()):Map.of("answer","Cześć, jestem J.A.R.V.I.S.");
   assertThat(name).isIn("orchestration__decide","conversation__answer");return new ModelResponse("","",List.of(new ModelToolCall("envelope",name,args)),"tool_calls",new ModelUsage(20,10,30));
  }).when(llama).toolChat(any(),anyList(),anyList(),any());
  doAnswer(i->{assertThat((List<?>)i.getArgument(2)).isEmpty();assertThat((Map<?,?>)i.getArgument(3)).isEmpty();Consumer<ModelStreamEvent> sink=i.getArgument(5);
   sink.accept(ModelStreamEvent.content("Cze\u015b\u0107, "));sink.accept(ModelStreamEvent.content("jestem J.A.R.V.I.S."));return new ModelResponse("Cze\u015b\u0107, jestem J.A.R.V.I.S.","",List.of(),"stop",new ModelUsage(20,10,30));
  }).when(llama).streamChat(any(),anyList(),anyList(),anyMap(),any(),any());
  assertThat(request("Cze\u015b\u0107").response()).isEqualTo("Cze\u015b\u0107, jestem J.A.R.V.I.S.");verify(llama,never()).toolChat(any(),anyList(),argThat(t->t.stream().anyMatch(d->d.name().equals("conversation__answer"))),any());verify(llama).streamChat(any(),anyList(),eq(List.of()),eq(Map.of()),any(),any());
 }
 @Test void taskExecutionUsesPinnedActiveEngine(){
  var selected=new InferenceControl.Selection("task-config","llamacpp","vision.gguf",Map.of());when(manager.selection()).thenReturn(selected);
  com.jarvis.common.companion.TaskExecutionContext.run("worker",()->InferenceSelectionContext.call(selected,()->{assertThat(request("siemka").response()).isEqualTo("Cześć!");return null;}));
  verify(llama).stream(anyString(),argThat(b->b.configurationId().equals("task-config")),anyString(),any(),anyList(),any());
  verify(ollama,never()).stream(anyString(),any(),anyString(),any(),anyList(),any());
 }
}

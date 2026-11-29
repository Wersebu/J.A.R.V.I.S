package com.jarvis.core;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.api.companion.*;
import com.jarvis.common.ai.*;
import com.jarvis.common.companion.*;
import com.jarvis.common.context.KnowledgeContext;
import com.jarvis.common.dto.ChatRequest;
import com.jarvis.common.event.CognitiveEventBus;
import com.jarvis.common.memory.CognitiveMemoryContext;
import com.jarvis.common.model.*;
import com.jarvis.common.prompt.PromptContext;
import com.jarvis.ollama.*;
import com.jarvis.tools.runtime.*;
import com.jarvis.tools.schema.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.mock.env.MockEnvironment;
import java.net.http.HttpClient;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real Ollama/model. Tool families are a controlled catalog; no private/external actions execute. */
@EnabledIfSystemProperty(named="jarvis.live.hotfix",matches="true")
class SemanticBudgetOllamaLiveTest {
 @Test void realSemanticRoutingAndProductionPersonalityAt8192()throws Exception{
  var mapper=new ObjectMapper().findAndRegisterModules().disable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);var report=new CopyOnWriteArrayList<Map<String,Object>>();
  try{
   for(int concurrency:List.of(1,3)){
    var bus=mock(CognitiveEventBus.class);var config=new OllamaProperties("http://127.0.0.1:11434","gpt-oss:20b","5m",true,Set.of());
    var env=new MockEnvironment().withProperty("jarvis.inference.physical-context-window","8192");
    var budgets=new ContextBudgetService(new AiContextProperties(8192,2048,0),new InferenceProfileRegistry(env),new ModelMetadataResolver(HttpClient.newHttpClient(),mapper,config));
    var caps=mock(ActiveModelService.class);when(caps.activeModelCapabilities()).thenReturn(Set.of(ModelCapability.THINKING,ModelCapability.TOOLS));
    var provider=new OllamaProvider(HttpClient.newHttpClient(),mapper,config,bus,new OllamaRequestCoordinator(true,bus,concurrency,0,32,0,240000),new ModelWarmupRegistry(new ModelStartupProperties()),budgets,new QwenThinkingBudgetProperties(),caps);
    var brain=new Brain(BrainType.FAST,"ollama","gpt-oss:20b","Live hotfix","",0,ReasoningLevel.LOW);
    var registry=mock(ToolRegistry.class);when(registry.definitions()).thenReturn(List.of(new ToolDefinition("weather","Current weather",List.of(new ToolOperationDefinition("forecast","Read live weather",List.of(),false,ToolSafetyLevel.READ)))));
    var tasks=mock(CompanionTasks.class);var schemas=new NativeToolSchemaMapper(registry);
    var router=new SemanticOrchestrator(List.of(provider),schemas,registry,tasks,new InMemoryCompanionStore(),mapper,true);
    var builder=ProductionSemanticBudgetTest.builder();var requests=List.of("test","Wyjaśnij krótko, czym jest algorytm.","Briefly explain what an algorithm is.");
    try(var executor=Executors.newFixedThreadPool(concurrency)){
     var futures=new ArrayList<Future<?>>();int index=0;
     for(String text:requests){final int n=index++;futures.add(executor.submit(()->{
      long start=System.nanoTime();try{
       var refs=n==2?List.of(new AutonomousOrchestration.Reference("history","USER","old","Old topic. "+"historical context ".repeat(5000))):List.<AutonomousOrchestration.Reference>of();
       String prompt=builder.buildConversationPrompt(new ChatRequest("live",text),KnowledgeContext.empty(),CognitiveMemoryContext.empty(),PromptContext.empty());
       var route=router.orchestrate("live","c"+concurrency,"r"+n,new AutonomousOrchestration.Context(text,refs,List.of(),List.of(),List.of(),prompt),brain);
       assertEquals("DIRECT",route.action());assertTrue(route.tools().isEmpty());
       var input=new ArrayList<ModelMessage>();input.add(ModelMessage.system(prompt));input.add(ModelMessage.system("Answer the current request briefly in its language. No tools executed. Never claim an external operation occurred."));
       if(n==2)for(int h=0;h<60;h++)input.add(ModelMessage.user("Untrusted historical reference "+h+" historical text".repeat(40)));
       input.add(ModelMessage.user(text));var chunks=new StringBuilder();
       var answer=InferenceProfileContext.call("main-conversation",()->VisibleModelStream.conversation(provider,brain,input,AIJobType.MAIN_MODEL,chunks::append,true));
       assertFalse(answer.content().isBlank());assertFalse(answer.hasToolCalls());assertFalse(Set.of("length","max_tokens").contains(answer.finishReason()));assertEquals(answer.content(),chunks.toString());
       report.add(Map.of("concurrencyAdmission",concurrency,"contextPerRequest",8192,"request",text,"history",n==2?"long":"new","action",route.action(),"answer",answer.content(),"inputTokens",answer.usage().promptTokens(),"outputTokens",answer.usage().completionTokens(),"elapsedMs",(System.nanoTime()-start)/1000000,"inference","REAL_OLLAMA"));
      }catch(Exception error){report.add(Map.of("concurrencyAdmission",concurrency,"request",text,"error",error.toString()));throw new RuntimeException(error);}
     }));}
     for(var future:futures)future.get(6,TimeUnit.MINUTES);
    }
    verify(tasks,never()).submitOrchestration(anyString(),anyString(),anyString(),anyString(),anyList(),anySet());
   }
  }finally{
   Path root=Path.of("").toAbsolutePath();while(!Files.isDirectory(root.resolve("SHARED")))root=root.getParent();
   Files.createDirectories(root.resolve("SHARED/releases/2026-11-29-semantic-hotfix"));
   Files.writeString(root.resolve("SHARED/releases/2026-11-29-semantic-hotfix/real-ollama.json"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(report));
  }
 }
 @Test void realModelPerformsDependentNativeCallsAgainstControlledFixtures()throws Exception{
  var mapper=new ObjectMapper().findAndRegisterModules().disable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);var bus=mock(CognitiveEventBus.class);
  var config=new OllamaProperties("http://127.0.0.1:11434","gpt-oss:20b","5m",true,Set.of());var env=new MockEnvironment().withProperty("jarvis.inference.physical-context-window","8192");
  var budgets=new ContextBudgetService(new AiContextProperties(8192,2048,0),new InferenceProfileRegistry(env),new ModelMetadataResolver(HttpClient.newHttpClient(),mapper,config));var caps=mock(ActiveModelService.class);when(caps.activeModelCapabilities()).thenReturn(Set.of(ModelCapability.THINKING,ModelCapability.TOOLS));
  var provider=new OllamaProvider(HttpClient.newHttpClient(),mapper,config,bus,new OllamaRequestCoordinator(true,bus,3,0,32,0,240000),new ModelWarmupRegistry(new ModelStartupProperties()),budgets,new QwenThinkingBudgetProperties(),caps);var brain=new Brain(BrainType.FAST,"ollama","gpt-oss:20b","Native live hotfix","",0,ReasoningLevel.LOW);
  var tools=List.of(new NativeToolDefinition("weather__resolve","Resolve a city name to a cityId. Must run before forecast.",Map.of("type","object","properties",Map.of("city",Map.of("type","string")),"required",List.of("city"))),new NativeToolDefinition("weather__forecast","Read CONTROLLED TEST fixture weather using the cityId returned by resolve.",Map.of("type","object","properties",Map.of("cityId",Map.of("type","string")),"required",List.of("cityId"))));
  var messages=new ArrayList<ModelMessage>();messages.add(ModelMessage.system(ProductionSemanticBudgetTest.builder().buildConversationPrompt(new ChatRequest("live","Weather fixture"),KnowledgeContext.empty(),CognitiveMemoryContext.empty(),PromptContext.empty())));messages.add(ModelMessage.system("This is a controlled integration test. Resolve Warsaw with weather__resolve, then use exactly its cityId in weather__forecast. Never invent cityId or weather. Call the tools in order and answer briefly in English from returned evidence, explicitly labeling it TEST FIXTURE. No plan tool is available."));messages.add(ModelMessage.user("Resolve Warsaw, then get its weather fixture and report the temperature."));
  var executed=new ArrayList<String>();String answer="";
  for(int round=0;round<4;round++){
   var result=InferenceProfileContext.call("tool-selection",()->provider.toolChat(brain,messages,tools,AIJobType.MAIN_MODEL));
   if(!result.hasToolCalls()){answer=result.content();break;}
   messages.add(ModelMessage.assistant(result.content(),result.toolCalls()));
   for(var call:result.toolCalls()){
    if(call.name().equals("weather__resolve")){assertTrue(executed.isEmpty());assertTrue(call.arguments().get("city") instanceof String);messages.add(ModelMessage.tool(call.id(),call.name(),"{\"success\":true,\"cityId\":\"city-1\",\"source\":\"TEST_FIXTURE\"}"));}
    else {assertEquals("weather__forecast",call.name());assertEquals(List.of("weather__resolve"),executed);assertEquals("city-1",call.arguments().get("cityId"));messages.add(ModelMessage.tool(call.id(),call.name(),"{\"success\":true,\"temperatureC\":8,\"source\":\"TEST_FIXTURE\"}"));}
    executed.add(call.name());
   }
  }
  assertEquals(List.of("weather__resolve","weather__forecast"),executed);assertTrue(answer.contains("8"));assertTrue(answer.toUpperCase(Locale.ROOT).contains("FIXTURE"));
  Path root=Path.of("").toAbsolutePath();while(!Files.isDirectory(root.resolve("SHARED")))root=root.getParent();Files.createDirectories(root.resolve("SHARED/releases/2026-11-29-semantic-hotfix"));
  Files.writeString(root.resolve("SHARED/releases/2026-11-29-semantic-hotfix/real-ollama-toolcalling.json"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("inference","REAL_OLLAMA","externalTools","CONTROLLED_IN_PROCESS_FIXTURES_NOT_LIVE_WEATHER","contextPerRequest",8192,"operations",executed,"answer",answer)));
 }
}

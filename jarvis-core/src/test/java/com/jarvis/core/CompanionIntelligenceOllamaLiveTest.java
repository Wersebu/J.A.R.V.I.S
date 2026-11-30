package com.jarvis.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.api.companion.*;
import com.jarvis.common.ai.*;
import com.jarvis.common.auth.CurrentUserContext;
import com.jarvis.common.companion.*;
import com.jarvis.common.event.CognitiveEventBus;
import com.jarvis.common.model.*;
import com.jarvis.ollama.*;
import com.jarvis.tools.*;
import com.jarvis.tools.dataset.StoreAuditDatasetService;
import com.jarvis.tools.runtime.*;
import com.jarvis.tools.schema.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.mock.env.MockEnvironment;
import java.net.http.HttpClient;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real local model and Core native loop. Source data and task admission remain explicit fixtures. */
@EnabledIfSystemProperty(named="jarvis.live.hotfix",matches="true")
class CompanionIntelligenceOllamaLiveTest {
 @Test @Timeout(240) void current8192ModelStreamsRoutesThreeGoalsAndExecutesNativeFixture()throws Exception{
  var json=new ObjectMapper().findAndRegisterModules().disable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);var report=new LinkedHashMap<String,Object>();
  report.put("model","gpt-oss:20b");report.put("providerResultsMocked",false);report.put("physicalContext",8192);report.put("sourceBoundary","CONTROLLED_READ_ONLY_FIXTURE_NOT_GMAIL_OR_LIVE_WEATHER");report.put("admissionBoundary","MOCK_RECEIPT_FOR_ROUTER_ASSERTIONS_ONLY");report.put("passed",false);
  Path workspace=Path.of("").toAbsolutePath();while(!Files.isDirectory(workspace.resolve("SHARED")))workspace=workspace.getParent();Path output=workspace.resolve("SHARED/validation/intelligence-real-ollama.json");
  try{
   var bus=mock(CognitiveEventBus.class);var config=new OllamaProperties("http://127.0.0.1:11434","gpt-oss:20b","5m",true,Set.of());
   var env=new MockEnvironment().withProperty("jarvis.inference.physical-context-window","8192");
   var budgets=new ContextBudgetService(new AiContextProperties(8192,2048,0),new InferenceProfileRegistry(env),new ModelMetadataResolver(HttpClient.newHttpClient(),json,config));
   var capabilities=mock(ActiveModelService.class);when(capabilities.activeModelCapabilities()).thenReturn(Set.of(ModelCapability.THINKING,ModelCapability.TOOLS));
   var provider=new OllamaProvider(HttpClient.newHttpClient(),json,config,bus,new OllamaRequestCoordinator(true,bus,1,0,32,0,240000),new ModelWarmupRegistry(new ModelStartupProperties()),budgets,new QwenThinkingBudgetProperties(),capabilities);
   var brain=new Brain(BrainType.FAST,"ollama","gpt-oss:20b","Real provider validation","",0,ReasoningLevel.LOW);
   CurrentUserContext.runAs("live-intelligence",()->{
    var chunks=new ArrayList<String>();var metrics=new LinkedHashMap<String,Object>();
    var answer=VisibleModelStream.conversation(provider,brain,List.of(ModelMessage.system("You are J.A.R.V.I.S. Answer briefly and naturally in Polish. No external operation occurred."),ModelMessage.user("Wyjaśnij w trzech krótkich zdaniach, czym jest algorytm.")),AIJobType.CHAT,chunks::add,metrics::putAll,true);
    assertFalse(answer.content().isBlank());assertEquals(answer.content(),String.join("",chunks));assertFalse(chunks.isEmpty());report.put("answerChunks",chunks.size());report.put("streamMetrics",metrics);
    var definitions=List.of(family("gmail","Read private email with authorized Gmail search","SEARCH"),family("exchange","Read published USD/EUR to PLN currency rates","RATE"),family("weather","Read weather forecasts for a place and date","GET"));
    var registry=mock(ToolRegistry.class);when(registry.definitions()).thenReturn(definitions);var tasks=mock(CompanionTasks.class);var now=java.time.Instant.now();
    when(tasks.submitOrchestration(anyString(),anyString(),anyString(),anyString(),anyList(),anySet(),eq(false))).thenReturn(new CompanionTasks.Task("router-admission-fixture","CONVERSATION","RUNNING",50,null,now,now,null,null));
    var decisions=new ArrayList<Object>();report.put("modelDecisions",decisions);
    AIProvider observed=new AIProvider(){public String provider(){return provider.provider();}public boolean supportsStreamingChat(){return true;}
     public com.jarvis.common.dto.ChatResponse chat(Brain b,String text){return provider.chat(b,text);}
     public void stream(String c,Brain b,String text,com.jarvis.common.event.ChatEventSink sink){provider.stream(c,b,text,sink);}
     public ModelResponse streamChat(Brain b,List<ModelMessage> messages,List<NativeToolDefinition> tools,Map<String,Object> schema,AIJobType job,java.util.function.Consumer<ModelStreamEvent> sink){var response=provider.streamChat(b,messages,tools,schema,job,sink);decisions.add(response.content());return response;}
     public ModelResponse toolChat(Brain b,List<ModelMessage> messages,List<NativeToolDefinition> tools,AIJobType job){var response=provider.toolChat(b,messages,tools,job);decisions.add(response.toolCalls());return response;}
    };
    var router=new SemanticOrchestrator(List.of(observed),new NativeToolSchemaMapper(registry),registry,tasks,new InMemoryCompanionStore(),json,true);
    var route=router.orchestrate("live-intelligence","conversation","request","Sprawdź 5 ostatnich maili od PMT, aktualne kursy USD i EUR do PLN oraz prognozę pogody na jutro w Warszawie.",brain);
    assertEquals("DELEGATE",route.action());var agents=org.mockito.ArgumentCaptor.forClass(List.class);verify(tasks).submitOrchestration(anyString(),anyString(),anyString(),anyString(),agents.capture(),anySet(),eq(false));assertEquals(3,agents.getValue().size());report.put("actualModelPlannedGoals",agents.getValue());
    var fixtureDefinitions=List.of(family("fixture","Read the explicitly controlled acceptance fixture, never live information","READ"));var fixtureRegistry=mock(ToolRegistry.class);when(fixtureRegistry.definitions()).thenReturn(fixtureDefinitions);var calls=new AtomicInteger();
    JarvisTool tool=new JarvisTool(){public String getName(){return "fixture";}public String getDescription(){return "Read-only fixture";}public ToolResult execute(ToolRequest r){calls.incrementAndGet();return new ToolResult(true,"fixture","READ",r.requestId(),r.conversationId(),false,List.of(),"Controlled fixture read",Map.of("value",42,"sourceMode","CONTROLLED_FIXTURE"),"","",false,"");}};
    ToolManager manager=new ToolManager(){public List<JarvisTool> listTools(){return List.of(tool);}public Optional<JarvisTool> findTool(String name){return name.equalsIgnoreCase("fixture")?Optional.of(tool):Optional.empty();}public ToolResult execute(ToolRequest r){return tool.execute(r);}};
    var loop=new NativeToolLoopService(List.of(provider),manager,q->ToolIntent.NO_TOOL,new ToolRuntimeProperties(true,8,8,2,60,"native"),bus,new ToolRuntimeDebugService(),json,new NativeToolSchemaMapper(fixtureRegistry),new StoreAuditDatasetService(bus));loop.setToolOutputStore(new ToolOutputStore());org.springframework.test.util.ReflectionTestUtils.setField(loop,"inferenceContextPolicy",budgets);
    var request=new ToolCallingRequest("native-request","live-fixture","Use fixture READ once and report its actual numeric value. This is a test fixture, not live data.","Read the controlled fixture","Acceptance",Map.of("semanticOrchestration",true,"workflowTools",List.of("fixture__read")),"You are J.A.R.V.I.S. Use native tools, never print tool arguments as a final answer.",brain,com.jarvis.common.knowledge.KnowledgeMode.FAST,List.of());
    var result=loop.execute(request);assertTrue(calls.get()>0);assertTrue(result.finalAnswer().contains("42"));report.put("nativeFixtureExecutions",calls.get());report.put("passed",true);
   });
  }finally{Files.writeString(output,json.writerWithDefaultPrettyPrinter().writeValueAsString(report)+"\n");}
 }
 private static ToolDefinition family(String name,String description,String operation){return new ToolDefinition(name,description,List.of(new ToolOperationDefinition(operation,description,List.of(new ToolArgumentDefinition("query","string",false,"Lookup details")),false,ToolSafetyLevel.READ)));}
}

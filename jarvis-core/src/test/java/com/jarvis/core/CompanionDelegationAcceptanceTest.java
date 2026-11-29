package com.jarvis.core;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.common.ai.*;
import com.jarvis.common.auth.CurrentUserContext;
import com.jarvis.common.companion.*;
import com.jarvis.api.companion.CompanionTasks;
import com.jarvis.core.gmail.GmailClient;
import com.jarvis.core.google.GoogleException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real Core pipeline/task engine/plans/GmailTool/delivery/SQLite memory; only LLM and Gmail HTTP are fixtures. */
class CompanionDelegationAcceptanceTest extends MultiEngineCognitivePipelineTest {
 @MockBean GmailClient gmail;
 @MockBean com.jarvis.core.google.GoogleOAuth oauth;
 @Autowired CompanionTasks tasks;
 @Autowired com.jarvis.api.service.ChatService chat;
 @Autowired com.jarvis.tools.taskplan.DynamicPlanService plans;
 @Autowired com.jarvis.memory.ConversationMemoryService memory;
 @MockBean com.jarvis.ollama.ModelMetadataResolver metadata;
 @org.junit.jupiter.api.BeforeEach void sourceMetadata(){
  when(metadata.resolve(anyString())).thenAnswer(i->new com.jarvis.ollama.ModelMetadataResolver.Metadata(i.getArgument(0),"fixture",24576,System.currentTimeMillis()));
  when(oauth.operationStatus(anyString(),any(),anyString())).thenAnswer(i->new com.jarvis.common.integration.IntegrationStatus("gmail",i.getArgument(2),com.jarvis.common.integration.IntegrationState.CONNECTED,true,true,Set.of(),Set.of(),Set.of(),"",java.time.Instant.now()));
 }
 final ObjectMapper json=new ObjectMapper();
 private ModelResponse call(String name,Map<String,Object> args){return new ModelResponse("","",List.of(new ModelToolCall("call-"+name,name,args)),"tool_calls",new ModelUsage(100,20,120));}
 private com.jarvis.memory.pipeline.PipelineContext workspaceRequest(String message,String conversation){
  var result=new java.util.concurrent.atomic.AtomicReference<com.jarvis.memory.pipeline.PipelineContext>();String id=UUID.randomUUID().toString();
  CurrentUserContext.runAs("engine-test",()->{bus.startRequest(id,conversation,e->{});try{
   var request=new com.jarvis.common.dto.ChatRequest(conversation,message,java.time.Instant.now(),null,List.of(),"","","","C:/fixture/mail-task");
   result.set(pipeline.execute(com.jarvis.memory.pipeline.PipelineContext.initial(conversation,id,request,null,null)));
  }finally{bus.finishRequest();}});return result.get();
 }
 static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> modes(){return java.util.stream.Stream.of(
  org.junit.jupiter.params.provider.Arguments.of("ollama","TOOLS"),org.junit.jupiter.params.provider.Arguments.of("ollama","DELEGATE"),
  org.junit.jupiter.params.provider.Arguments.of("llamacpp","TOOLS"),org.junit.jupiter.params.provider.Arguments.of("llamacpp","DELEGATE"));}
 @ParameterizedTest @org.junit.jupiter.params.provider.MethodSource("modes")
 void gmailRunsAsynchronouslyWhileConversationAndOtherTasksRemainAvailable(String engine,String routeAction)throws Exception {
  var active=engine.equals("ollama")?ollama:llama;
  when(oauth.operationStatus(anyString(),any(),anyString())).thenAnswer(i->new com.jarvis.common.integration.IntegrationStatus("gmail",i.getArgument(2),com.jarvis.common.integration.IntegrationState.CONNECTED,true,true,Set.of(),Set.of(),Set.of(),"",java.time.Instant.now()));
  when(manager.selection()).thenReturn(new InferenceControl.Selection("delegation-"+engine,engine,"model",Map.of("contextSize",24576,"parallelSlots",3,"maxOutputTokens",2048,"declaredCapabilities",engine.equals("llamacpp")?List.of("TOOLS"):List.of("TOOLS","STRUCTURED_OUTPUT"))));
  var entered=new CountDownLatch(2);var release=new CountDownLatch(1);var queries=new CopyOnWriteArrayList<String>();
  when(gmail.list(anyString(),anyString(),anyString(),anyMap())).thenAnswer(i->{String query=i.getArgument(2);queries.add(query);
   if(query.contains("OFFLINE"))throw new GoogleException("INTEGRATION_UNAVAILABLE","Gmail unavailable");
   entered.countDown();release.await(8,TimeUnit.SECONDS);
   return Map.of("messages",java.util.stream.IntStream.rangeClosed(1,5).mapToObj(n->Map.of("id","mail-"+n,"subject","PMT-"+n,"from","pmt@example.org","date","2026-11-29","body","Verified source "+n)).toList());
  });
  doAnswer(i->{Map<String,Object> schema=i.getArgument(3);List<ModelMessage> messages=i.getArgument(1);String last=messages.stream().filter(m->m.role().equals("user")).reduce((a,b)->b).map(ModelMessage::content).orElse("");
   boolean route=((Map<?,?>)schema.getOrDefault("properties",Map.of())).containsKey("deliverables");
   String answer;
   if(route){String goal=json.readTree(last).path("CURRENT_REQUEST").path("message").asText();
    answer=json.writeValueAsString(Map.of("currentIntent",goal,"action",routeAction,"answer","","families",List.of("gmail"),"operations",List.of("gmail__search"),"deliverables",List.of(Map.of("name","Odczyt Gmail","goal",goal,"families",List.of("gmail"),"requiresResearch",false,"subject",goal))));
   }else{String text=last.contains("OFFLINE")?"Integracja Gmail jest niedostępna; nie potwierdzam wiadomości.":last.contains("PMT-1")?"Ostatnie maile: PMT-1, PMT-2, PMT-3, PMT-4, PMT-5.":"Jestem J.A.R.V.I.S.";
    answer=json.writeValueAsString(Map.of("action","DIRECT","answer",text));}
   ((Consumer<ModelStreamEvent>)i.getArgument(5)).accept(ModelStreamEvent.content(answer));
   return new ModelResponse(answer,"",List.of(),"stop",new ModelUsage(100,20,120));
  }).when(active).streamChat(any(),anyList(),anyList(),anyMap(),any(),any());
  doAnswer(i->{List<NativeToolDefinition> offered=i.getArgument(2);List<ModelMessage> messages=i.getArgument(1);
   if(offered.stream().anyMatch(t->t.name().equals("conversation__title")))return new ModelResponse("Poczta","",List.of(),"stop",new ModelUsage(10,2,12));
   String lastUser=messages.stream().filter(m->m.role().equals("user")).reduce((a,b)->b).map(ModelMessage::content).orElse("");
   if(offered.stream().anyMatch(t->t.name().equals("orchestration__decide"))){
    String goal=json.readTree(lastUser).path("CURRENT_REQUEST").path("message").asText();
    return call("orchestration__decide",Map.of("currentIntent",goal,"action",routeAction,"answer","","families",List.of("gmail"),"operations",List.of("gmail__search"),"deliverables",List.of(Map.of("name","Odczyt Gmail","goal",goal,"families",List.of("gmail"),"requiresResearch",false,"subject",goal))));
   }
   if(offered.stream().anyMatch(t->t.name().equals("conversation__answer")))return call("conversation__answer",Map.of("answer",lastUser.contains("OFFLINE")?"Integracja Gmail jest niedostępna; nie potwierdzam wiadomości.":lastUser.contains("PMT-1")?"Ostatnie maile: PMT-1, PMT-2, PMT-3, PMT-4, PMT-5.":"Jestem J.A.R.V.I.S."));
   assertThat(com.jarvis.tools.runtime.NativeToolLoopService.currentRequest().context().getOrDefault("workingDirectory","")).isEqualTo(routeAction.equals("DELEGATE")?"C:/fixture/mail-task":"");
   assertThat(TaskExecutionContext.current()).isNotBlank();assertThat(InferencePriorityContext.effective(AIJobType.MAIN_MODEL)).isEqualTo(AIJobType.BACKGROUND);
   assertThat(offered).anyMatch(t->t.name().equals("taskplan__create"));
   var plan=plans.find("engine-test",TaskExecutionContext.current());
   if(plan.isEmpty())return call("taskplan__create",Map.of("title","Odczyt Gmail","steps",List.of("Odczytaj wiadomości")));
   var step=plan.get().steps().getFirst();
   if(step.status().equals("PENDING"))return call("taskplan__update_step",Map.of("expectedRevision",plan.get().revision(),"stepId",step.stepId(),"status","IN_PROGRESS"));
   var result=messages.stream().filter(m->m.role().equals("tool")&&m.toolName().equals("gmail__search")).reduce((a,b)->b);
   if(result.isPresent()){
    if(result.get().content().contains("INTEGRATION_UNAVAILABLE"))throw new AIProviderException("INTEGRATION_UNAVAILABLE");
    if(!step.status().equals("COMPLETED")){
     var receipt=json.readTree(result.get().content()).findValue("executionEvidenceRef");String evidence=receipt==null?"":receipt.asText();assertThat(evidence).as(result.get().content()).isNotBlank();
     return call("taskplan__update_step",Map.of("expectedRevision",plan.get().revision(),"stepId",step.stepId(),"status","COMPLETED","resultSummary","Wiadomości odczytane","evidenceRef",evidence));
    }
    if(!plan.get().status().equals("COMPLETED"))return call("taskplan__complete",Map.of("expectedRevision",plan.get().revision()));
    return new ModelResponse("Odczytano: PMT-1, PMT-2, PMT-3, PMT-4, PMT-5.","",List.of(),"stop",new ModelUsage(100,20,120));
   }
   String goal=messages.stream().filter(m->m.role().equals("user")).map(ModelMessage::content).reduce((a,b)->a).orElse("");
   return new ModelResponse("","",List.of(new ModelToolCall("search","gmail__search",Map.of("query","from:"+(goal.contains("OFFLINE")?"OFFLINE":goal.contains("OTHER")?"OTHER":"PMT"),"limit",5))),"tool_calls",new ModelUsage(100,20,120));
  }).when(active).toolChat(any(),anyList(),anyList(),any());
  String conversation="async-"+engine+"-"+routeAction;var roots=new ArrayList<String>();
  try {
   var first=routeAction.equals("DELEGATE")?workspaceRequest("Sprawdź 5 ostatnich maili od PMT",conversation):request("Sprawdź 5 ostatnich maili od PMT",conversation);String firstId=String.valueOf(first.metadata().get("delegatedTaskId"));roots.add(firstId);
   assertThat(firstId).isNotEqualTo("null");assertThat(first.response()).contains("Przyjęto").doesNotContain("gmail__search","arguments");
   var second=routeAction.equals("DELEGATE")?workspaceRequest("Sprawdź 5 ostatnich maili od OTHER",conversation):request("Sprawdź 5 ostatnich maili od OTHER",conversation);String secondId=String.valueOf(second.metadata().get("delegatedTaskId"));roots.add(secondId);
   assertThat(entered.await(4,TimeUnit.SECONDS)).isTrue();
   try(var pool=Executors.newSingleThreadExecutor()){
    var direct=pool.submit(()->{var response=new java.util.concurrent.atomic.AtomicReference<String>();CurrentUserContext.runAs("engine-test",()->response.set(chat.chat(new com.jarvis.common.dto.ChatRequest(conversation,"Kim jesteś?")).response()));return response.get();});assertThat(direct.get(3,TimeUnit.SECONDS)).contains("J.A.R.V.I.S.");
   }
   assertThat(release.getCount()).isEqualTo(1);assertThat(tasks.get("engine-test",firstId).state()).isEqualTo("RUNNING");
   var child=tasks.list("engine-test").stream().filter(t->firstId.equals(tasks.info("engine-test",t.taskId()).get("rootTaskId"))&&!t.taskId().equals(firstId)).findFirst().orElseThrow();
   tasks.instruct("engine-test",child.taskId(),"Podaj też temat wiadomości.");tasks.cancel("engine-test",secondId);
   var unavailable=routeAction.equals("DELEGATE")?workspaceRequest("Sprawdź maile od OFFLINE",conversation):request("Sprawdź maile od OFFLINE",conversation);roots.add(String.valueOf(unavailable.metadata().get("delegatedTaskId")));
   release.countDown();
   long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
   while(System.nanoTime()<end){var saved=new java.util.concurrent.atomic.AtomicReference<List<com.jarvis.common.memory.ConversationMessage>>();CurrentUserContext.runAs("engine-test",()->saved.set(memory.getMessages(conversation)));if(saved.get().stream().anyMatch(m->m.requestId().startsWith("task-group/")&&m.content().contains("PMT-5"))&&saved.get().stream().anyMatch(m->m.requestId().startsWith("task-group/")&&m.content().contains("niedostępna")))break;Thread.sleep(20);}
   var saved=new java.util.concurrent.atomic.AtomicReference<List<com.jarvis.common.memory.ConversationMessage>>();CurrentUserContext.runAs("engine-test",()->saved.set(memory.getMessages(conversation)));
   assertThat(saved.get()).anyMatch(m->m.requestId().startsWith("task-group/")&&m.content().contains("PMT-5"));
   assertThat(tasks.plan("engine-test",firstId).status()).isEqualTo("COMPLETED");
   assertThat(tasks.plan("engine-test",child.taskId()).status()).isEqualTo("COMPLETED");
   assertThat(tasks.get("engine-test",roots.getLast()).state()).isIn("FAILED","PARTIALLY_COMPLETED");
   assertThat(saved.get()).anyMatch(m->m.requestId().startsWith("task-group/")&&m.content().contains("niedostępna"));
   assertThat(tasks.get("engine-test",secondId).state()).isIn("CANCELLED","CANCEL_REQUESTED");
   assertThat(queries).contains("from:PMT","from:OTHER","from:OFFLINE");
   assertThat(saved.get().stream().map(com.jarvis.common.memory.ConversationMessage::content)).noneMatch(t->t.contains("\"name\":\"gmail__search\""));
  }finally{release.countDown();for(String root:roots)if(!root.equals("null"))tasks.cancel("engine-test",root);}
 }
}

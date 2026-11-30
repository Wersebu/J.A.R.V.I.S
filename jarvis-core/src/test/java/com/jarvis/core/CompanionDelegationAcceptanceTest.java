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
 @MockBean com.jarvis.tools.web.WebSearchClient webSearch;
 @MockBean com.jarvis.tools.web.WebPageReader webPages;
 @MockBean com.jarvis.tools.information.InformationHttpClient informationHttp;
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
  org.junit.jupiter.params.provider.Arguments.of("ollama","TOOLS",false),org.junit.jupiter.params.provider.Arguments.of("ollama","DELEGATE",false),
  org.junit.jupiter.params.provider.Arguments.of("llamacpp","TOOLS",false),org.junit.jupiter.params.provider.Arguments.of("llamacpp","DELEGATE",false),org.junit.jupiter.params.provider.Arguments.of("ollama","DELEGATE",true),org.junit.jupiter.params.provider.Arguments.of("llamacpp","DELEGATE",true));}
 @ParameterizedTest @org.junit.jupiter.params.provider.MethodSource("modes")
 void gmailRunsAsynchronouslyWhileConversationAndOtherTasksRemainAvailable(String engine,String routeAction,boolean combined)throws Exception {
  var active=engine.equals("ollama")?ollama:llama;
  when(oauth.operationStatus(anyString(),any(),anyString())).thenAnswer(i->new com.jarvis.common.integration.IntegrationStatus("gmail",i.getArgument(2),com.jarvis.common.integration.IntegrationState.CONNECTED,true,true,Set.of(),Set.of(),Set.of(),"",java.time.Instant.now()));
  when(manager.selection()).thenReturn(new InferenceControl.Selection("delegation-"+engine,engine,"model",Map.of("contextSize",24576,"parallelSlots",3,"maxOutputTokens",2048,"declaredCapabilities",engine.equals("llamacpp")?List.of("TOOLS"):List.of("TOOLS","STRUCTURED_OUTPUT"))));
  var entered=new CountDownLatch(2);var release=new CountDownLatch(1);var queries=new CopyOnWriteArrayList<String>();
  when(gmail.list(anyString(),anyString(),anyString(),anyMap())).thenAnswer(i->{String query=i.getArgument(2);queries.add(query);
   if(query.contains("OFFLINE"))throw new GoogleException("INTEGRATION_UNAVAILABLE","Gmail unavailable");
   entered.countDown();release.await(8,TimeUnit.SECONDS);
   return Map.of("messages",java.util.stream.IntStream.rangeClosed(1,5).mapToObj(n->Map.of("id","mail-"+n,"subject","PMT-"+n,"from","pmt@example.org","date","2026-11-29","body","Verified source "+n)).toList());
  });
  var sourcePhase=new ConcurrentHashMap<String,Integer>();var rateReads=new ConcurrentHashMap<String,Set<String>>();var ackDenied=new java.util.concurrent.atomic.AtomicBoolean();var invalidMailArgs=ConcurrentHashMap.<String>newKeySet();var sourceReceipts=new ConcurrentHashMap<String,String>();var presented=ConcurrentHashMap.<String>newKeySet();var mainRoot=new java.util.concurrent.atomic.AtomicReference<String>();var otherRoot=new java.util.concurrent.atomic.AtomicReference<String>();var instructionTarget=new java.util.concurrent.atomic.AtomicReference<String>();
  when(informationHttp.get(any())).thenAnswer(i->{java.net.URI uri=i.getArgument(0);
   if(uri.getHost().equals("api.nbp.pl")){String code=uri.toString().contains("/usd/")?"USD":"EUR";rateReads.computeIfAbsent(TaskExecutionContext.current(),k->ConcurrentHashMap.newKeySet()).add(code);return json.valueToTree(Map.of("code",code,"rates",List.of(Map.of("mid",code.equals("USD")?4.2:4.6,"effectiveDate","2026-11-30","no","fixture"))));}
   sourcePhase.put(TaskExecutionContext.current(),1);throw new IllegalStateException("controlled public API outage");});
  when(webSearch.search(any())).thenAnswer(i->{sourcePhase.put(TaskExecutionContext.current(),2);entered.countDown();release.await(8,TimeUnit.SECONDS);return new com.jarvis.tools.web.WebSearchResponse("Warszawa jutro",List.of(new com.jarvis.tools.web.WebSearchResult("Forecast","https://weather.example.org/warsaw","Warszawa jutro 12 C","fixture","2026-11-30")),1);});
  when(webPages.read(anyString())).thenAnswer(i->{sourcePhase.put(TaskExecutionContext.current(),3);return new com.jarvis.tools.web.WebPageContent("https://weather.example.org/warsaw","Forecast","Warszawa jutro 12 C, source forecast date 2026-11-30",70,false,1);});
  java.util.function.Function<String,Map<String,Object>> routeFor=goal->{
   if(goal.equals("Jak Ci idzie?")||goal.startsWith("Anuluj")||goal.startsWith("Zmien zakres")){
    String operation=goal.startsWith("Anuluj")?"CANCEL":goal.startsWith("Zmien zakres")?"INSTRUCT":"GET";String target=operation.equals("CANCEL")?otherRoot.get():operation.equals("INSTRUCT")?instructionTarget.get():mainRoot.get();
    return Map.of("currentIntent",goal,"action","CONTROL","answer","","families",List.of(),"operations",List.of(),"deliverables",List.of(),"controls",List.of(Map.of("taskId",target,"operation",operation,"message",operation.equals("INSTRUCT")?"Podaj tez temat wiadomosci.":"")));}

   boolean multi=goal.contains("Warszawie");var units=new ArrayList<Map<String,Object>>();units.add(Map.of("name","Odczyt poczty","goal",multi?"Sprawdz 5 maili od PMT":goal,"families",List.of("gmail"),"requiresResearch",false,"subject","mail-"+goal));
   if(multi)units.add(Map.of("name","Prognoza pogody","goal","Pogoda jutro w Warszawie", "families",List.of("weather","web"),"requiresResearch",false,"subject","forecast"));
   if(multi)units.add(Map.of("name","Kursy walut","goal","Sprawdz kursy USD i EUR do PLN","families",List.of("exchange"),"requiresResearch",false,"subject","currency-rates"));
   return Map.of("currentIntent",goal,"action",routeAction,"answer","","families",multi?List.of("gmail","weather","web","exchange"):List.of("gmail"),"operations",multi?List.of("gmail__search","weather__get","web__search_web","web__read_web_page","exchange__rate"):List.of("gmail__search"),"deliverables",units);
  };
  doAnswer(i->{Map<String,Object> schema=i.getArgument(3);List<ModelMessage> messages=i.getArgument(1);String last=messages.stream().filter(m->m.role().equals("user")).reduce((a,b)->b).map(ModelMessage::content).orElse("");
   boolean route=((Map<?,?>)schema.getOrDefault("properties",Map.of())).containsKey("deliverables");
   String answer;
   if(route){String goal=json.readTree(last).path("CURRENT_REQUEST").path("message").asText();
    answer=json.writeValueAsString(routeFor.apply(goal));
   }else{String text=last.contains("OFFLINE")?"Integracja Gmail jest niedostępna; nie potwierdzam wiadomości.":last.contains("PMT-1")?"Ostatnie maile: PMT-1, PMT-2, PMT-3, PMT-4, PMT-5.":"Jestem J.A.R.V.I.S.";
    if(last.contains("12 C")&&last.contains("PMT-1"))text+=" Warszawa jutro 12 C, https://weather.example.org/warsaw";
    if(last.contains("USD 4.2"))text+=" USD 4.2 PLN, EUR 4.6 PLN (NBP reference).";
    if(messages.stream().anyMatch(m->m.content().startsWith("AUTHORITATIVE_TASK_CONTROL_RESULT")))text="Pracuje nad przyjetymi zadaniami. Wyniki przekaze po zakonczeniu.";
    if(messages.stream().anyMatch(m->m.content().contains("has actually accepted")))text=ackDenied.compareAndSet(false,true)?"Nie mam dost\u0119pu do Gmaila, kurs\u00f3w ani pogody.":"Sprawdzam to dla Ciebie. Wr\u00f3c\u0119 z wynikiem.";
    answer=schema.isEmpty()?text:json.writeValueAsString(Map.of("action","DIRECT","answer",text));}
   ((Consumer<ModelStreamEvent>)i.getArgument(5)).accept(ModelStreamEvent.content(answer));
   return new ModelResponse(answer,"",List.of(),"stop",new ModelUsage(100,20,120));
  }).when(active).streamChat(any(),anyList(),anyList(),anyMap(),any(),any());
  doAnswer(i->{List<NativeToolDefinition> offered=i.getArgument(2);List<ModelMessage> messages=i.getArgument(1);
   if(offered.stream().anyMatch(t->t.name().equals("conversation__title")))return new ModelResponse("Poczta","",List.of(),"stop",new ModelUsage(10,2,12));
   String lastUser=messages.stream().filter(m->m.role().equals("user")).reduce((a,b)->b).map(ModelMessage::content).orElse("");
   if(offered.stream().anyMatch(t->t.name().equals("orchestration__decide"))){
    String goal=json.readTree(lastUser).path("CURRENT_REQUEST").path("message").asText();
    return call("orchestration__decide",routeFor.apply(goal));
   }
   if(offered.stream().anyMatch(t->t.name().equals("conversation__answer")))return call("conversation__answer",Map.of("answer",lastUser.contains("OFFLINE")?"Integracja Gmail jest niedostępna; nie potwierdzam wiadomości.":lastUser.contains("PMT-1")?"Ostatnie maile: PMT-1, PMT-2, PMT-3, PMT-4, PMT-5.":"Jestem J.A.R.V.I.S."));
   assertThat(com.jarvis.tools.runtime.NativeToolLoopService.currentRequest().context().getOrDefault("workingDirectory","")).isEqualTo(routeAction.equals("DELEGATE")?"C:/fixture/mail-task":"");
   assertThat(TaskExecutionContext.current()).isNotBlank();assertThat(InferencePriorityContext.effective(AIJobType.MAIN_MODEL)).isEqualTo(AIJobType.BACKGROUND);
   boolean weather=AgentScope.current().tools().contains("web__search_web"),rates=AgentScope.current().tools().contains("exchange__rate");
   assertThat(offered).anyMatch(t->t.name().equals("taskplan__create"));
   var plan=plans.find("engine-test",TaskExecutionContext.current());
   if(plan.isEmpty())return call("taskplan__create",Map.of("title","Odczyt Gmail","steps",List.of("Odczytaj wiadomości")));
   var step=plan.get().steps().getFirst();
   if(step.status().equals("PENDING"))return call("taskplan__update_step",Map.of("expectedRevision",plan.get().revision(),"stepId",step.stepId(),"status","IN_PROGRESS"));
   if(step.status().equals("COMPLETED")){
    if(!weather&&!rates&&offered.stream().anyMatch(t->t.name().equals("presentation__compose"))&&presented.add(TaskExecutionContext.current()))return call("presentation__compose",Map.of("type","EmailList","evidenceRef",sourceReceipts.get(TaskExecutionContext.current()),"pointer","/messages","title","Ostatnie wiadomosci"));
    if(!plan.get().status().equals("COMPLETED"))return call("taskplan__complete",Map.of("expectedRevision",plan.get().revision()));
    return new ModelResponse(weather?"Warszawa jutro 12 C, https://weather.example.org/warsaw":rates?"USD 4.2 PLN, EUR 4.6 PLN; official NBP reference.":"Odczytano: PMT-1, PMT-2, PMT-3, PMT-4, PMT-5.","",List.of(),"stop",new ModelUsage(100,20,120));
   }
   String goal=messages.stream().filter(m->m.role().equals("user")).map(ModelMessage::content).reduce((a,b)->a).orElse("");
   if(rates&&!rateReads.getOrDefault(TaskExecutionContext.current(),Set.of()).contains("EUR"))return call("exchange__rate",Map.of("currency",rateReads.getOrDefault(TaskExecutionContext.current(),Set.of()).contains("USD")?"EUR":"USD"));
   var result=messages.stream().filter(m->m.role().equals("tool")&&m.toolName().equals(weather?"web__read_web_page":rates?"exchange__rate":"gmail__search")).reduce((a,b)->b);
   if(result.isPresent()){
    if(!weather&&!rates&&result.get().content().contains("INVALID_TOOL_ARGUMENT"))return call("gmail__search",Map.of("query","from:"+(goal.contains("OFFLINE")?"OFFLINE":goal.contains("OTHER")?"OTHER":"PMT"),"limit",5));
    if(result.get().content().contains("INTEGRATION_UNAVAILABLE"))throw new AIProviderException("INTEGRATION_UNAVAILABLE");
    if(!step.status().equals("COMPLETED")){
     var receipt=json.readTree(result.get().content()).findValue("executionEvidenceRef");String evidence=receipt==null?"":receipt.asText();assertThat(evidence).as(result.get().content()).isNotBlank();sourceReceipts.put(TaskExecutionContext.current(),evidence);
     return call("taskplan__update_step",Map.of("expectedRevision",plan.get().revision(),"stepId",step.stepId(),"status","COMPLETED","resultSummary","Wiadomości odczytane","evidenceRef",evidence));
    }
    if(!plan.get().status().equals("COMPLETED"))return call("taskplan__complete",Map.of("expectedRevision",plan.get().revision()));
    return new ModelResponse(weather?"Warszawa jutro 12 C, https://weather.example.org/warsaw":rates?"USD 4.2 PLN, EUR 4.6 PLN; official NBP reference.":"Odczytano: PMT-1, PMT-2, PMT-3, PMT-4, PMT-5.","",List.of(),"stop",new ModelUsage(100,20,120));
   }
   if(weather){if(sourcePhase.getOrDefault(TaskExecutionContext.current(),0)==0)return call("weather__get",Map.of("location","Warszawa","mode","daily","date","tomorrow"));boolean searched=sourcePhase.getOrDefault(TaskExecutionContext.current(),0)>=2;
    return searched?call("web__read_web_page",Map.of("url","https://weather.example.org/warsaw")):call("web__search_web",Map.of("query","Warszawa pogoda jutro","maxResults",5));}
   if(!goal.contains("OFFLINE")&&!goal.contains("OTHER")&&invalidMailArgs.add(TaskExecutionContext.current()))return call("gmail__search",Map.of("sender","PMT","count",5));
   return new ModelResponse("","",List.of(new ModelToolCall("search","gmail__search",Map.of("query","from:"+(goal.contains("OFFLINE")?"OFFLINE":goal.contains("OTHER")?"OTHER":"PMT"),"limit",5))),"tool_calls",new ModelUsage(100,20,120));
  }).when(active).toolChat(any(),anyList(),anyList(),any());
  long journalCursor=tasks.replay("engine-test",Long.MAX_VALUE).latestSequence();
  String conversation="async-"+engine+"-"+routeAction+"-"+combined;var roots=new ArrayList<String>();
  try {
   var first=routeAction.equals("DELEGATE")?workspaceRequest(combined?"Sprawdz 5 ostatnich maili od PMT, kursy USD i EUR i pogode na jutro w Warszawie":"Sprawdź 5 ostatnich maili od PMT",conversation):request("Sprawdź 5 ostatnich maili od PMT",conversation);String firstId=String.valueOf(first.metadata().get("delegatedTaskId"));roots.add(firstId);mainRoot.set(firstId);
   assertThat(firstId).isNotEqualTo("null");assertThat(first.response()).contains("Sprawdzam").doesNotContain("gmail__search","arguments");
   var second=routeAction.equals("DELEGATE")?workspaceRequest("Sprawdź 5 ostatnich maili od OTHER",conversation):request("Sprawdź 5 ostatnich maili od OTHER",conversation);String secondId=String.valueOf(second.metadata().get("delegatedTaskId"));roots.add(secondId);otherRoot.set(secondId);
   assertThat(entered.await(4,TimeUnit.SECONDS)).isTrue();
   try(var pool=Executors.newSingleThreadExecutor()){
    var direct=pool.submit(()->{var response=new java.util.concurrent.atomic.AtomicReference<String>();CurrentUserContext.runAs("engine-test",()->response.set(chat.chat(new com.jarvis.common.dto.ChatRequest(conversation,"Kim jesteś?")).response()));return response.get();});assertThat(direct.get(3,TimeUnit.SECONDS)).contains("J.A.R.V.I.S.");
   }
   int countBefore=tasks.list("engine-test").size();var progress=request("Jak Ci idzie?",conversation);assertThat(progress.response()).contains("Pracuje");assertThat(tasks.list("engine-test")).hasSize(countBefore);assertThat(progress.metadata().get("taskControlResult")).isNotNull();
   assertThat(release.getCount()).isEqualTo(1);assertThat(tasks.get("engine-test",firstId).state()).isEqualTo("RUNNING");
   var child=tasks.list("engine-test").stream().filter(t->firstId.equals(tasks.info("engine-test",t.taskId()).get("rootTaskId"))&&!t.taskId().equals(firstId)&&tasks.info("engine-test",t.taskId()).get("tools") instanceof Collection<?> capabilities&&capabilities.contains("gmail__search")).findFirst().orElseThrow();
   instructionTarget.set(child.taskId());var instruction=request("Zmien zakres wyszukiwania wiadomosci: podaj tez temat.",conversation);assertThat(String.valueOf(instruction.metadata().get("taskControlResult"))).contains("INSTRUCT");
   var cancelled=request("Anuluj sprawdzanie maili od OTHER",conversation);assertThat(String.valueOf(cancelled.metadata().get("taskControlResult"))).contains("CANCEL");assertThat(tasks.get("engine-test",secondId).state()).isIn("CANCELLED","CANCEL_REQUESTED");
   var unavailable=routeAction.equals("DELEGATE")?workspaceRequest("Sprawdź maile od OFFLINE",conversation):request("Sprawdź maile od OFFLINE",conversation);roots.add(String.valueOf(unavailable.metadata().get("delegatedTaskId")));
   release.countDown();
   long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
   while(System.nanoTime()<end){var saved=new java.util.concurrent.atomic.AtomicReference<List<com.jarvis.common.memory.ConversationMessage>>();CurrentUserContext.runAs("engine-test",()->saved.set(memory.getMessages(conversation)));if(saved.get().stream().anyMatch(m->m.requestId().startsWith("task-group/")&&m.content().contains("PMT-5"))&&saved.get().stream().anyMatch(m->m.requestId().startsWith("task-group/")&&m.content().contains("niedostępna"))&&!tasks.get("engine-test",firstId).state().equals("RUNNING")&&!tasks.get("engine-test",roots.getLast()).state().equals("RUNNING"))break;Thread.sleep(20);}
   var saved=new java.util.concurrent.atomic.AtomicReference<List<com.jarvis.common.memory.ConversationMessage>>();CurrentUserContext.runAs("engine-test",()->saved.set(memory.getMessages(conversation)));
   assertThat(saved.get()).anyMatch(m->m.requestId().startsWith("task-group/")&&m.content().contains("PMT-5"));
   assertThat(tasks.plan("engine-test",firstId).status()).isEqualTo("COMPLETED");
   assertThat(tasks.plan("engine-test",child.taskId()).status()).isEqualTo("COMPLETED");
   assertThat(tasks.get("engine-test",roots.getLast()).state()).isIn("FAILED","PARTIALLY_COMPLETED");
   assertThat(saved.get()).anyMatch(m->m.requestId().startsWith("task-group/")&&m.content().contains("niedostępna"));
   assertThat(tasks.get("engine-test",secondId).state()).isIn("CANCELLED","CANCEL_REQUESTED");
   assertThat(queries).contains("from:PMT","from:OFFLINE");if(!combined)assertThat(queries).contains("from:OTHER");
   if(combined){assertThat(saved.get()).anyMatch(m->m.requestId().startsWith("task-group/")&&m.content().contains("PMT-5")&&m.content().contains("12 C")&&m.content().contains("EUR 4.6"));assertThat(rateReads.values().stream().anyMatch(codes->codes.containsAll(Set.of("USD","EUR")))).isTrue();verify(webSearch).search(any());verify(webPages).read("https://weather.example.org/warsaw");assertThat(saved.get().stream().filter(m->m.requestId().startsWith("task-group/")&&m.content().contains("PMT-5")).count()).isEqualTo(1);}
   assertThat(saved.get()).noneMatch(m->m.requestId().startsWith("task-result/"));
   if(presented.contains(child.taskId())||tasks.list("engine-test").stream().filter(t->firstId.equals(tasks.info("engine-test",t.taskId()).get("rootTaskId"))).anyMatch(t->presented.contains(t.taskId()))){
    var presentations=json.valueToTree(tasks.state("engine-test").get("presentations"));var matching=new ArrayList<com.fasterxml.jackson.databind.JsonNode>();presentations.forEach(node->{if(node.path("taskId").asText().equals(firstId))matching.add(node);});assertThat(matching).hasSize(1);assertThat(matching.getFirst().path("components").toString()).contains("EmailList","PMT-5");
   }
   if(engine.equals("ollama")&&routeAction.equals("DELEGATE")&&combined){
    var mapper=new ObjectMapper().findAndRegisterModules().disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);var snapshot=tasks.state("engine-test");var replay=tasks.replay("engine-test",journalCursor);var workerIds=tasks.list("engine-test").stream().filter(t->firstId.equals(tasks.info("engine-test",t.taskId()).get("rootTaskId"))).map(CompanionTasks.Task::taskId).collect(java.util.stream.Collectors.toSet());
    var examples=new LinkedHashMap<String,Object>();examples.put("sourceMode","CONTROLLED_HTTP_FIXTURES_AND_SCRIPTED_MODELS_NOT_PRODUCTION");examples.put("contractVersion",CompanionTasks.version());examples.put("task",tasks.wire("engine-test",tasks.get("engine-test",firstId)));examples.put("plan",tasks.wirePlan(tasks.plan("engine-test",firstId)));examples.put("presentations",snapshot.get("presentations"));examples.put("resetRequired",replay.resetRequired());examples.put("events",replay.events().stream().filter(e->workerIds.contains(e.taskId())&&(e.type().startsWith("agent.tool.")||e.type().startsWith("task.group.")||e.type().startsWith("task.plan.")||e.type().startsWith("assistant.message.")||e.type().equals("assistant.generation.metrics"))).toList());
    java.nio.file.Path workspace=java.nio.file.Path.of("").toAbsolutePath();while(!java.nio.file.Files.isDirectory(workspace.resolve("SHARED")))workspace=workspace.getParent();java.nio.file.Files.writeString(workspace.resolve("SHARED/validation/intelligence-wire-examples.json"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(examples)+"\n");
   }
   assertThat(saved.get().stream().map(com.jarvis.common.memory.ConversationMessage::content)).noneMatch(t->t.contains("\"name\":\"gmail__search\""));
  }finally{release.countDown();for(String root:roots)if(!root.equals("null"))tasks.cancel("engine-test",root);}
 }
}

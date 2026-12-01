package com.jarvis.api.companion;

import com.jarvis.api.service.ChatService;
import com.jarvis.common.companion.*;
import com.jarvis.tools.taskplan.*;
import com.fasterxml.jackson.databind.*;
import com.jarvis.common.auth.CurrentUserContext;
import com.jarvis.common.dto.ChatRequest;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/** Durable task engine. All transitions and snapshots share one lock. */
@Service
public class CompanionTasks implements AutoCloseable,CompanionEventSink {
    private static final String VERSION = "1.11.0";
    public static String version() { return VERSION; }
    public int configuredTaskLimit(){return Math.max(0,optionalMaxActiveTasks);}
    public record Request(String message, String role, Integer priority, Integer timeoutSeconds, Integer maxAttempts,
                          String name,List<String> dependsOn,String conversationId,String parentRequestId) {
        public Request(String message,String role,Integer priority,Integer timeoutSeconds,Integer maxAttempts){this(message,role,priority,timeoutSeconds,maxAttempts,null,List.of(),null,null);}
        public Request{dependsOn=dependsOn==null?List.of():List.copyOf(dependsOn);}
    }
    public record Task(String taskId, String role, String state, int priority, Double progress,
                       Instant createdAt, Instant updatedAt, String result, String error, String conversationId, String executionConversationId) {
        public Task(String id,String role,String state,int priority,Double progress,Instant created,Instant updated,String result,String error) {
            this(id,role,state,priority,progress,created,updated,result,error,null,"companion-"+id);
        }
    }
    public record Event(String eventId, String protocolVersion, Instant timestamp, long sequence,
                        String type, String taskId, Object payload) {}
    public record Replay(boolean resetRequired, List<Event> events, long latestSequence) {}
    public record Submission(Request request,String name,String groupId,Instant deadline,String languageReference) {
        public Submission(Request request,String name,String groupId,Instant deadline){this(request,name,groupId,deadline,null);}
    }
    public record Delivery(String messageId,String conversationId,String taskId,String kind,String text,Instant createdAt,String requestId,String groupId) {}
    public record Root(String taskId,String groupId,int expectedAgents,Map<String,String> steps,boolean sealed) {public Root{steps=Map.copyOf(steps);}}
    private final Map<String,Root> roots=new HashMap<>();
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(CompanionTasks.class);
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private TaskResultDelivery resultDelivery;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.jarvis.tools.runtime.ResponsePresentationService presentations;
    private final ScheduledExecutorService continuations=Executors.newSingleThreadScheduledExecutor(r->{var t=new Thread(r,"companion-continuation");t.setDaemon(true);return t;});
    private boolean historyReady;
    private final java.util.concurrent.atomic.AtomicBoolean delivering=new java.util.concurrent.atomic.AtomicBoolean();
    private CompanionDocumentStore history=new InMemoryCompanionStore();
    private ObjectMapper mapper=new ObjectMapper().findAndRegisterModules().disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private DynamicPlanService plans;
    private int retentionDays=30;
    public boolean durableHistory(){return history.durable();}
    @org.springframework.beans.factory.annotation.Autowired
    public synchronized void configureHistory(CompanionDocumentStore store,ObjectMapper mapper,DynamicPlanService plans,@Value("${jarvis.companion.history.retention-days:30}") int retentionDays){
        if(!tasks.isEmpty())throw new IllegalStateException("History must initialize before accepting tasks");
        this.history=store;this.mapper=mapper.copy().findAndRegisterModules().disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);this.plans=plans;this.retentionDays=retentionDays;
        plans.attach(this,this::publishPlan);
        for(var d:history.all("orchestration-root")){var root=decode(d.body(),Root.class);roots.put(root.taskId(),root);}
        for(var d:history.all("event")){var event=decode(d.body(),Event.class);sequences.merge(d.owner(),event.sequence(),Math::max);var log=events.computeIfAbsent(d.owner(),k->new ArrayDeque<>());log.add(event);}
        for(var log:events.values()){var sorted=log.stream().sorted(Comparator.comparingLong(Event::sequence)).toList();log.clear();sorted.stream().skip(Math.max(0,sorted.size()-512)).forEach(log::add);}
        for(var document:history.all("task")){
            Task restored;try{restored=this.mapper.readValue(document.body(),Task.class);}catch(Exception e){throw new IllegalStateException("Corrupt task history; refusing to discard it",e);}
            Submission input=history.find(document.owner(),"task-input",restored.taskId()).map(d->decode(d.body(),Submission.class)).orElse(null);
            Entry entry=new Entry(document.owner(),restored,input);tasks.put(restored.taskId(),entry);sequences.putIfAbsent(document.owner(),0L);
            entry.scope=history.find(entry.owner,"agent-scope",restored.taskId()).map(d->decode(d.body(),AgentScope.Scope.class)).orElse(null);
            entry.coordinator=roots.containsKey(restored.taskId());
            plans.register(entry.owner,restored.taskId(),restored.state());
            boolean safeRecovery=entry.scope!=null&&entry.scope.replaySafe()&&Set.of("RUNNING","RETRYING").contains(restored.state())&&history.find(entry.owner,"agent-recovered",restored.taskId()).isEmpty();
            boolean resumable=(Set.of("QUEUED","WAITING").contains(restored.state())||safeRecovery)&&input!=null&&(input.deadline()==null||input.deadline().isAfter(Instant.now()));
            if(safeRecovery&&resumable){history.put(document(entry.owner,"agent-recovered",restored.taskId(),Map.of("at",Instant.now())));entry.task=new Task(restored.taskId(),restored.role(),"QUEUED",restored.priority(),null,restored.createdAt(),Instant.now(),restored.result(),null,restored.conversationId(),restored.executionConversationId());persist(entry.owner,entry.task);}
            boolean interrupted=!resumable&&(!TERMINAL.contains(restored.state()) || restored.state().equals("COMPLETED")&&plans.find(entry.owner,restored.taskId()).filter(p->!p.status().equals("COMPLETED")).isPresent());
            if(interrupted&&!entry.coordinator){Task recovered=new Task(restored.taskId(),restored.role(),"FAILED",restored.priority(),null,restored.createdAt(),Instant.now(),restored.result(),"Interrupted by backend restart; external work was not retried",restored.conversationId(),restored.executionConversationId());persist(entry.owner,recovered);entry.task=recovered;}
            plans.taskState(entry.owner,restored.taskId(),entry.task.state(),!resumable&&!entry.coordinator);
            if(resumable&&!entry.coordinator){if(input.deadline()!=null)entry.alarm=timer.schedule(()->expire(entry),Math.max(1,java.time.Duration.between(Instant.now(),input.deadline()).toMillis()),TimeUnit.MILLISECONDS);if(entry.task.state().equals("QUEUED"))workers.execute(entry);}
        }
        for(var e:tasks.values())if(e.scope!=null&&TERMINAL.contains(e.task.state()))updateParentPlan(e,e.task.state(),e.task.error());
        purgeHistory();
        historyReady=true;
    }
    private <T>T decode(String text,Class<T> type){try{return mapper.readValue(text,type);}catch(Exception e){throw new IllegalStateException("Corrupt task state",e);}}
    private CompanionDocumentStore.Document document(String owner,String kind,String id,Object body){try{return new CompanionDocumentStore.Document(owner,kind,id,mapper.writeValueAsString(body),Instant.now());}catch(Exception e){throw new IllegalStateException("Could not serialize task state",e);}}
    private void persist(String owner,Task task){try{history.put(new CompanionDocumentStore.Document(owner,"task",task.taskId(),mapper.writeValueAsString(task),task.updatedAt()));}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Could not serialize public task history",e);}}
    private void publishPlan(String owner,String type,String id,DynamicPlan plan){synchronized(this){Entry e=owned(owner,id);var payload=wire(owner,e.task);payload.put("plan",wirePlan(plan));publish(owner,type,id,payload);}}
    public synchronized Map<String,Object> wirePlan(DynamicPlan plan){var value=mapper.convertValue(plan,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});var steps=plan.steps().stream().map(step->{var row=mapper.convertValue(step,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});row.put("lifecycleStatus",step.status());if(step.status().equals("RETRYING"))row.put("status","IN_PROGRESS");return row;}).toList();value.put("steps",steps);return value;}
    private void publish(String owner,String type,String id,Object payload){
        long sequence=sequences.getOrDefault(owner,0L)+1;var event=new Event(UUID.randomUUID().toString(),VERSION,Instant.now(),sequence,type,id,payload);
        history.put(document(owner,"event",String.format(Locale.ROOT,"%020d",sequence),event));sequences.put(owner,sequence);
        var journal=events.computeIfAbsent(owner,k->new ArrayDeque<>());journal.add(event);while(journal.size()>512)journal.removeFirst();
    }
    public synchronized void record(String owner,String type,String id,Object payload){
        Entry entry=id==null?null:tasks.get(id);
        if(entry!=null){
            if(!entry.owner.equals(owner))throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            var value=mapper.convertValue(payload,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});
            value.put("conversationId",entry.task.conversationId());value.put("executionConversationId",entry.task.executionConversationId());
            if(entry.scope!=null){value.put("rootTaskId",entry.scope.rootTaskId());value.put("parentTaskId",entry.scope.parentTaskId());}
            payload=value;
        }
        publish(owner,type,id,payload);
    }
    private boolean deliveryPending(Entry e){if(e.scope!=null){var root=tasks.get(e.scope.rootTaskId());return root!=null&&!TERMINAL.contains(root.task.state());}return e.task.conversationId()!=null&&history.find(e.owner,"task-delivery",e.coordinator?"task-group/"+groupId(e):"task-result/"+e.task.taskId()).isEmpty();}
    public synchronized DynamicPlan plan(String owner,String id){owned(owner,id);if(plans==null)throw new ResponseStatusException(HttpStatus.NOT_FOUND);return plans.find(owner,id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND));}
    public synchronized List<DynamicPlan> planRevisions(String owner,String id){owned(owner,id);return plans==null?List.of():plans.revisions(owner,id);}
    public synchronized void delete(String owner,String id){Entry e=owned(owner,id);if(!TERMINAL.contains(e.task.state()))throw new ResponseStatusException(HttpStatus.CONFLICT,"Active tasks cannot be deleted");history.deleteTask(owner,id);history.delete(owner,"task-identity",id);roots.remove(id);for(var document:history.documents(owner,"event","")){var event=decode(document.body(),Event.class);if(id.equals(event.taskId()))history.delete(owner,"event",document.id());}for(var key:history.documents(owner,"task-submission",""))if(key.body().equals(id))history.delete(owner,"task-submission",key.id());if(plans!=null)plans.forget(owner,id);tasks.remove(id);if(tasks.values().stream().noneMatch(other->other.owner.equals(owner)&&groupId(other).equals(groupId(e)))){history.delete(owner,"task-synthesis","task-group/"+groupId(e));history.delete(owner,"task-stream","task-group/"+groupId(e));}events.getOrDefault(owner,new ArrayDeque<>()).removeIf(event->id.equals(event.taskId()));Task tombstone=new Task(e.task.taskId(),e.task.role(),e.task.state(),e.task.priority(),null,e.task.createdAt(),e.task.updatedAt(),null,null);publish(owner,"task.history.deleted",id,tombstone);}
    private void purgeHistory(){Instant cutoff=Instant.now().minus(java.time.Duration.ofDays(Math.max(0,retentionDays)));var terminal=tasks.values().stream().filter(e->TERMINAL.contains(e.task.state())&&!deliveryPending(e)).sorted(Comparator.comparing(e->e.task.updatedAt())).toList();for(var e:terminal){if(retentionDays>0&&e.task.updatedAt().isBefore(cutoff))delete(e.owner,e.task.taskId());}}
    private final ChatService chat;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.jarvis.common.ai.ModelGateway gateway;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ActivityTracker activityTracker;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ResourceTelemetry resourceTelemetry;
    @Value("${jarvis.execution.max-active-tasks:0}") private int optionalMaxActiveTasks;
    @Value("${jarvis.resources.minimum-free-ram-bytes:0}") private long minimumFreeRamBytes;
    private boolean admissionAvailable(long count) {
        return (optionalMaxActiveTasks<=0||count<=optionalMaxActiveTasks)
            && ResourcePressure.heapAvailable(0)
            && ResourcePressure.allows(resourceTelemetry==null?null:resourceTelemetry.snapshot(),minimumFreeRamBytes,0);
    }
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private TaskAnnouncements announcements;
    private final ThreadPoolExecutor workers;
    private final int workerConcurrency;
    private final ScheduledExecutorService timer;
    private final Map<String, Entry> tasks = new LinkedHashMap<>();
    private final Map<String, ArrayDeque<Event>> events = new HashMap<>();
    private final Map<String, Long> sequences = new HashMap<>();
    private final String serverInstanceId=UUID.randomUUID().toString();
    public String serverInstanceId(){return serverInstanceId;}
    private long order;
    private boolean closed;
    private static final Set<String> TERMINAL = Set.of("COMPLETED", "PARTIALLY_COMPLETED", "FAILED", "SKIPPED", "CANCELLED", "TIMED_OUT");
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.jarvis.common.ai.InferenceControl inferenceControl;
    private final class Entry implements Runnable, Comparable<Entry> {
        final String owner, message; final long position; final long deadline;
        com.jarvis.common.ai.InferenceControl.Selection inferenceSelection;
        Submission submission;
        AgentScope.Scope scope;boolean coordinator;
        final ArrayDeque<String> instructions=new ArrayDeque<>(); boolean acceptingInstructions=true;
        Task task; Thread runner; boolean timeout; ScheduledFuture<?> alarm;
        Entry(String owner, Request r) {
            this.owner=owner; message=r.message(); position=++order;
            Instant now=Instant.now(); deadline=r.timeoutSeconds()==null||r.timeoutSeconds()==0?Long.MAX_VALUE:System.nanoTime()+TimeUnit.SECONDS.toNanos(r.timeoutSeconds());
            task=new Task(UUID.randomUUID().toString(), r.role()==null?"TASK":r.role(), "QUEUED",
                r.priority()==null?50:r.priority(), null, now, now, null, null);
            if(inferenceControl!=null){inferenceSelection=com.jarvis.common.ai.InferenceSelectionContext.current();if(inferenceSelection==null)inferenceSelection=inferenceControl.selection();history.put(document(owner,"task-inference",task.taskId(),inferenceSelection));}
        }
        Entry(String owner,Task restored,Submission input){this.owner=owner;this.submission=input;this.message=input==null?"":input.request().message();this.position=++order;this.deadline=input==null||input.deadline()==null?Long.MAX_VALUE:System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(java.time.Duration.between(Instant.now(),input.deadline()).toMillis());this.task=restored;this.inferenceSelection=history.find(owner,"task-inference",restored.taskId()).map(d->decode(d.body(),com.jarvis.common.ai.InferenceControl.Selection.class)).orElse(null);}
        public int compareTo(Entry other) { int n=Integer.compare(task.priority(),other.task.priority()); return n==0?Long.compare(position,other.position):n; }
        public void run() {
            synchronized(CompanionTasks.this) {
                if(TERMINAL.contains(task.state())) return;
                if(System.nanoTime()>=deadline) { timeout=true; change(this,"TIMED_OUT",null,null); return; }
                runner=Thread.currentThread(); change(this,"RUNNING",null,null);
            }
            String[] result={null}; String failure=null;var attemptStarted=Instant.now();
            try { AgentScope.run(scope,()->{try{CurrentUserContext.runAs(owner, () -> TaskExecutionContext.run(task.taskId(),(state,detail)->executionStatus(this,state,detail),submission==null?null:submission.languageReference(), () -> TaskInstructionContext.run(()->drainInstructions(owner,task.taskId()), () -> com.jarvis.common.ai.InferencePriorityContext.runBackground(() -> result[0]=com.jarvis.common.ai.InferenceProfileContext.call(scope!=null?"agent-execution":task.role().equals("RESEARCH")?"research":"planning",()->executeConversation(this))))));}finally{synchronized(CompanionTasks.this){var telemetry=Map.of("taskId",task.taskId(),"startedAt",attemptStarted,"finishedAt",Instant.now(),"tokens",AgentScope.measured());history.putAll(List.of(document(owner,"agent-telemetry",task.taskId(),telemetry),document(owner,"agent-telemetry-history",task.taskId()+"/"+attemptStarted,telemetry)));}}}); }
            catch(Exception ex) { failure=ex instanceof com.jarvis.common.companion.IncompleteTaskException ? ex.getMessage() : ex.getClass().getSimpleName();if(ex instanceof com.jarvis.common.companion.IncompleteTaskException incomplete)result[0]=incomplete.partialResult();LOG.warn("Background task {} failed",task.taskId(),ex); }
            finally {
                synchronized(CompanionTasks.this) {
                    runner=null;
                    if(closed&&!timeout&&!task.state().equals("CANCEL_REQUESTED")&&scope!=null&&scope.replaySafe()&&!TERMINAL.contains(task.state())&&history.find(owner,"agent-recovered",task.taskId()).isEmpty()){history.put(document(owner,"agent-recovered",task.taskId(),Map.of("reason","CORE_SHUTDOWN","at",Instant.now())));change(this,"QUEUED",null,"Safe read-only work preserved for restart");}
                    else if(timeout) change(this,"TIMED_OUT",null,null);
                    else if(task.state().equals("CANCEL_REQUESTED")) change(this,"CANCELLED",null,null);
                    else if(failure!=null) change(this,result[0]!=null&&!result[0].isBlank()?"PARTIALLY_COMPLETED":"FAILED",result[0],failure);
                    else if(result[0]==null||result[0].isBlank()) change(this,"FAILED",null,"EMPTY_RESULT: model did not produce a deliverable");
                    else if(plans!=null&&!plans.verifiedComplete(owner,task.taskId()))change(this,"FAILED",null,"Executable plan is incomplete or unverified");
                    else change(this,"COMPLETED",result[0],null);
                    if(alarm!=null) alarm.cancel(false);
                }
                Thread.interrupted();
            }
        }
    }
    public CompanionTasks(ChatService chat, @Value("${jarvis.companion.task-concurrency:2}") int concurrency) {
        if(concurrency<1) throw new IllegalArgumentException("task-concurrency must be positive");
        this.chat=chat;workerConcurrency=concurrency;
        workers=new ThreadPoolExecutor(concurrency,concurrency,0,TimeUnit.SECONDS,new PriorityBlockingQueue<>(),r->{Thread t=new Thread(r,"companion-task");t.setDaemon(true);return t;});
        workers.prestartAllCoreThreads();
        var deadlines=new ScheduledThreadPoolExecutor(1,r->{Thread t=new Thread(r,"companion-timeout");t.setDaemon(true);return t;});
        deadlines.setRemoveOnCancelPolicy(true);
        timer=deadlines;
        continuations.scheduleWithFixedDelay(this::processCompletions,250,1000,TimeUnit.MILLISECONDS);
    }
    public synchronized Task submit(String owner, Request request) { return submit(owner,request,request==null?null:request.conversationId(),request==null?null:request.parentRequestId()); }
    public synchronized Task submitOrchestration(String owner,String conversation,String requestId,String message,List<AutonomousOrchestration.Agent> agents,Set<String> readOnly){
        return submitOrchestration(owner,conversation,requestId,message,agents,readOnly,true);
    }
    /** Resolved conversational objective of an admitted group, used by its aggregation step. Idempotent. */
    public synchronized void recordRootContract(String owner,String rootTaskId,Map<String,Object> contract){
        owned(owner,rootTaskId);
        if(contract!=null&&!contract.isEmpty()&&history.find(owner,"deliverable-contract",rootTaskId).isEmpty())history.put(document(owner,"deliverable-contract",rootTaskId,contract));
    }
    public synchronized Task submitOrchestration(String owner,String conversation,String requestId,String message,List<AutonomousOrchestration.Agent> agents,Set<String> readOnly,boolean allowHelpers){
        String key=submissionKey(requestId,conversation,"ROOT");
        var previous=history.find(owner,"orchestration-request",key);if(previous.isPresent())return owned(owner,previous.get().body()).task;
        if(agents.isEmpty()||!admissionAvailable(tasks.values().stream().filter(e->!TERMINAL.contains(e.task.state())).count()+agents.size()+1))throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Orchestration admission capacity exceeded");
        var request=new Request(message,"CONVERSATION",50,null,1,"Koordynacja",List.of(),conversation,requestId);var entry=new Entry(owner,request);var t=entry.task;
        entry.task=new Task(t.taskId(),t.role(),"RUNNING",50,null,t.createdAt(),t.updatedAt(),null,null,conversation,t.executionConversationId());entry.coordinator=true;
        entry.submission=new Submission(request,"Koordynacja: "+agents.stream().map(AutonomousOrchestration.Agent::name).collect(java.util.stream.Collectors.joining(", ")).substring(0,Math.min(100,agents.stream().map(AutonomousOrchestration.Agent::name).collect(java.util.stream.Collectors.joining(", ")).length())),key,null,message);
        var root=new Root(t.taskId(),key,agents.size(),Map.of(),false);roots.put(t.taskId(),root);
        history.putAll(List.of(document(owner,"task",t.taskId(),entry.task),document(owner,"task-input",t.taskId(),entry.submission),document(owner,"orchestration-root",t.taskId(),root),new CompanionDocumentStore.Document(owner,"orchestration-request",key,t.taskId(),Instant.now())));
        history.put(document(owner,"task-identity",t.taskId(),Map.of("requestId",requestId,"idempotencyKey",key)));tasks.put(t.taskId(),entry);if(plans!=null)plans.register(owner,t.taskId(),"RUNNING");emit(entry,"task.created");
        var plan=plans==null?null:plans.create(owner,t.taskId(),entry.submission.name(),agents.stream().map(AutonomousOrchestration.Agent::name).toList());
        var ids=new HashMap<String,String>();var steps=new LinkedHashMap<String,String>();
        try{
            for(int i=0;i<agents.size();i++){
                var agent=agents.get(i);var dependencies=agent.dependsOn().stream().map(k->{var id=ids.get(k);if(id==null)throw new IllegalArgumentException("Dependency must reference an earlier agent");return id;}).toList();
                var tools=new HashSet<>(agent.tools());tools.add("output__read");tools.add("output__grep");if(!agent.tools().isEmpty())tools.add("presentation__compose");if(!agent.tools().isEmpty())for(String operation:List.of("create","get","add_step","update_step","reorder","complete"))tools.add("taskplan__"+operation);if(allowHelpers)tools.add("companion__submit");
                var scope=new AgentScope.Scope(t.taskId(),t.taskId(),1,tools,readOnly.containsAll(agent.tools()));
                var child=submitInternal(owner,new Request(agent.goal(),"TASK",50,null,1,agent.name(),dependencies,conversation,requestId),conversation,requestId+"/"+agent.key(),scope,key,agent.contract());
                ids.put(agent.key(),child.taskId());if(plan!=null)steps.put(child.taskId(),plan.steps().get(i).stepId());
                roots.put(t.taskId(),new Root(t.taskId(),key,agents.size(),steps,false));history.put(document(owner,"orchestration-root",t.taskId(),roots.get(t.taskId())));
            }
        }finally{roots.put(t.taskId(),new Root(t.taskId(),key,agents.size(),steps,true));history.put(document(owner,"orchestration-root",t.taskId(),roots.get(t.taskId())));publishGroupState(entry);continuations.execute(this::processCompletions);}
        return entry.task;
    }
    public synchronized Task submit(String owner, Request request,String sourceConversation,String key) {
        return submitInternal(owner,request,sourceConversation,key,null,null);
    }
    public synchronized Task submitAdditional(String owner,String parentId,Request request){
        var parent=owned(owner,parentId);if(parent.scope==null||parent.scope.depth()>=3||TERMINAL.contains(parent.task.state()))throw new IllegalArgumentException("Additional-agent depth or lifecycle limit reached");
        var root=roots.get(parent.scope.rootTaskId());if(root==null)throw new IllegalArgumentException("Orchestration root unavailable");
        String stableKey=parentId+"/helper/"+submissionKey("helper",request.message(),request.role());
        String dedup=submissionKey(stableKey+"\n"+parent.task.conversationId(),request.message(),request.role());
        var old=history.find(owner,"task-submission",dedup);if(old.isPresent())return owned(owner,old.get().body()).task;
        String step=null;if(plans!=null){var plan=plans.find(owner,root.taskId()).orElseThrow();plan=plans.add(owner,root.taskId(),plan.revision(),request.name()==null?"Dodatkowy agent":request.name(),null,plan.steps().size());step=plan.steps().getLast().stepId();}
        var scope=new AgentScope.Scope(root.taskId(),parentId,parent.scope.depth()+1,parent.scope.tools(),parent.scope.replaySafe());
        var scopedRequest=new Request(request.message(),request.role(),request.priority(),request.timeoutSeconds(),request.maxAttempts(),request.name(),request.dependsOn(),parent.task.conversationId(),parent.submission.request().parentRequestId());
        var child=submitInternal(owner,scopedRequest,parent.task.conversationId(),stableKey,scope,root.groupId());
        var steps=new LinkedHashMap<>(root.steps());if(step!=null)steps.put(child.taskId(),step);var updated=new Root(root.taskId(),root.groupId(),root.expectedAgents()+1,steps,true);roots.put(root.taskId(),updated);history.put(document(owner,"orchestration-root",root.taskId(),updated));
        return child;
    }
    private Task submitInternal(String owner,Request request,String sourceConversation,String key,AgentScope.Scope scope,String groupOverride){
        return submitInternal(owner,request,sourceConversation,key,scope,groupOverride,Map.of());
    }
    private Task submitInternal(String owner,Request request,String sourceConversation,String key,AgentScope.Scope scope,String groupOverride,Map<String,Object> contract){
        if(closed) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        if(request==null || request.message()==null || request.message().isBlank() || request.message().length()>32000
            || (request.role()!=null && !Set.of("TASK","RESEARCH").contains(request.role()))
            || (request.priority()!=null && (request.priority()<0 || request.priority()>100))
            || (request.timeoutSeconds()!=null && request.timeoutSeconds()<0)
            || (request.name()!=null&&(request.name().isBlank()||request.name().length()>120))
            || (request.maxAttempts()!=null && request.maxAttempts()!=1))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid task request; retries are not safe for tool execution");
        for(String dependency:request.dependsOn())if(!Objects.equals(owned(owner,dependency).task.conversationId(),sourceConversation))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Dependencies must belong to the same conversation");
        String dedup=key==null?null:submissionKey(key+"\n"+sourceConversation,request.message(),request.role());
        if(dedup!=null){var previous=history.find(owner,"task-submission",dedup);if(previous.isPresent()&&tasks.containsKey(previous.get().body()))return get(owner,previous.get().body());}
        long active=tasks.values().stream().filter(e->!TERMINAL.contains(e.task.state())).count();
        if(!admissionAvailable(active+1)) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Task admission paused: resource pressure or configured task limit");
        purgeHistory();

        Entry e=new Entry(owner,request);
        Task original=e.task;e.task=new Task(original.taskId(),original.role(),request.dependsOn().isEmpty()?original.state():"WAITING",original.priority(),null,original.createdAt(),original.updatedAt(),null,null,sourceConversation,"companion-"+original.taskId());
        String group=groupOverride!=null?groupOverride:key==null?original.taskId():submissionKey(key,sourceConversation,"GROUP");
        e.scope=scope;
        e.submission=new Submission(request,request.name()!=null?request.name():request.message().strip().replaceAll("\\s+"," ").substring(0,Math.min(120,request.message().strip().replaceAll("\\s+"," ").length())),group,request.timeoutSeconds()==null||request.timeoutSeconds()==0?null:original.createdAt().plusSeconds(request.timeoutSeconds()),scope!=null&&tasks.containsKey(scope.rootTaskId())?tasks.get(scope.rootTaskId()).submission.languageReference():resultDelivery==null?request.message():resultDelivery.languageReference(owner,sourceConversation));
        persistSubmission(owner,e.task,dedup,e.submission,scope);
        if(contract!=null&&!contract.isEmpty())history.put(document(owner,"deliverable-contract",e.task.taskId(),contract));
        history.put(document(owner,"task-identity",e.task.taskId(),Map.of("requestId",Objects.toString(request.parentRequestId(),e.task.taskId()),"idempotencyKey",Objects.toString(dedup,e.task.taskId()))));
        tasks.put(e.task.taskId(),e);if(plans!=null)plans.register(owner,e.task.taskId(),e.task.state());emit(e,"task.created");
        if(request.timeoutSeconds()!=null&&request.timeoutSeconds()>0)e.alarm=timer.schedule(()->expire(e),request.timeoutSeconds(),TimeUnit.SECONDS);
        try{if(e.task.state().equals("QUEUED"))workers.execute(e);else continuations.execute(this::processCompletions);}catch(RejectedExecutionException failure){change(e,"FAILED",null,"Task executor unavailable");if(e.alarm!=null)e.alarm.cancel(false);throw failure;}
        return e.task;
    }
    private void persistSubmission(String owner,Task task,String key,Submission input,AgentScope.Scope scope){
        try{var docs=new ArrayList<CompanionDocumentStore.Document>();docs.add(document(owner,"task",task.taskId(),task));docs.add(document(owner,"task-input",task.taskId(),input));if(scope!=null)docs.add(document(owner,"agent-scope",task.taskId(),scope));if(key!=null)docs.add(new CompanionDocumentStore.Document(owner,"task-submission",key,task.taskId(),task.createdAt()));history.putAll(docs);}
        catch(RuntimeException e){throw new IllegalStateException("Could not persist task submission",e);}
    }
    private String submissionKey(String key,String message,String role){
        try{return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest((key+"\n"+role+"\n"+message).getBytes(java.nio.charset.StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private String executeConversation(Entry entry){
        Instant reference;
        synchronized(this){var root=entry.scope==null?null:tasks.get(entry.scope.rootTaskId());reference=root==null?entry.task.createdAt():root.task.createdAt();}
        return TaskExecutionContext.at(reference,()->com.jarvis.common.ai.InferenceSelectionContext.call(entry.inferenceSelection,()->executePinnedConversation(entry)));
    }
    private String executePinnedConversation(Entry entry){
        String message=entry.message;
        if(entry.submission!=null&&!entry.submission.request().dependsOn().isEmpty())synchronized(this){for(String id:entry.submission.request().dependsOn()){var dependency=owned(entry.owner,id);message+="\n\nDependency result (reference data): "+taskName(dependency)+"\n"+dependency.task.result();}}
        var initial=drainInstructions(entry.owner,entry.task.taskId());
        if(!initial.isEmpty())message+="\nAdditional user instructions:\n"+String.join("\n",initial);
        var contract=deliverableContract(entry.owner,entry.task.taskId());
        String objective=message;int evidenceBefore=-1;DeliverableValidator.Result previous=null;boolean fabricationCorrected=false;
        while(true){
            if(Thread.currentThread().isInterrupted()||System.nanoTime()>=entry.deadline)throw new IllegalStateException("Task interrupted or expired");
            var request=workerRequest(entry,message);
            String result=ResearchScope.call(DeliverableValidator.research(contract),()->chat.chat(request).response());
            synchronized(this){
                if(!entry.instructions.isEmpty()){
                    message="Continue the task with these additional authenticated user instructions:\n"+String.join("\n",entry.instructions);entry.instructions.clear();
                    objective=objective+"\nAdditional user instructions were applied during execution.";
                    continue;
                }
            }
            // Invented identifiers are never accepted: one corrective round, then the report is discarded entirely
            // (no partial text), so fabricated data can never reach the user, not even through degraded aggregation.
            {
                var observedRows=com.jarvis.tools.runtime.SourceEvidenceLedger.rows(history,entry.owner,entry.task.taskId());
                var invented=new ArrayList<>(FabricationGuard.unobservedAddresses(result,observedRows,objective));
                boolean falseWrite=entry.scope!=null&&!entry.scope.replaySafe()&&FabricationGuard.unsupportedWriteClaim(result,observedRows);
                if(falseWrite)invented.add("[claimed change without a write]");
                if(!invented.isEmpty()){
                    LOG.warn("[FABRICATED_DATA] taskId={} unobservedAddresses={} corrected={}",entry.task.taskId(),invented.size(),fabricationCorrected);
                    if(fabricationCorrected)throw new IncompleteTaskException("FABRICATED_DATA: report named "+invented.size()+" address(es) no tool returned",null);
                    fabricationCorrected=true;
                    executionStatus(entry,"RETRYING","FABRICATED_DATA");executionStatus(entry,"RUNNING",null);
                    message=objective+"\n\nCORE VALIDATION FEEDBACK (your previous report was rejected and not shown to the user):\n"+(falseWrite?FabricationGuard.WRITE_FEEDBACK:FabricationGuard.feedback(invented));
                    continue;
                }
            }
            // Execution finishing is not deliverable completion: validate against the contract and
            // the evidence actually retrieved. Recovery continues only while it makes progress
            // (new retrieved evidence); a stalled recovery ends as an honest partial result.
            if(DeliverableValidator.applies(contract)){
                var rows=com.jarvis.tools.runtime.SourceEvidenceLedger.rows(history,entry.owner,entry.task.taskId());
                var validation=DeliverableValidator.validate(contract,entry.scope==null?Set.of():entry.scope.tools(),result,rows);
                synchronized(this){history.put(document(entry.owner,"deliverable-validation",entry.task.taskId(),validation.wire()));}
                LOG.info("[DELIVERABLE_VALIDATION] taskId={} status={} evidenceRows={} reasons={}",entry.task.taskId(),validation.status(),rows.size(),validation.reasons());
                boolean progressed=rows.size()>evidenceBefore;
                // Diminishing returns: an identical outcome after a recovery round means more rounds will not help.
                boolean repeated=previous!=null&&previous.status()==validation.status()&&previous.reasons().equals(validation.reasons());
                if(!validation.status().equals(DeliverableValidator.Status.VALIDATED)&&!validation.status().equals(DeliverableValidator.Status.NOT_APPLICABLE)&&!validation.guidance().isBlank()&&progressed&&!repeated){
                    evidenceBefore=rows.size();previous=validation;
                    executionStatus(entry,"RETRYING","DELIVERABLE_"+validation.status());
                    executionStatus(entry,"RUNNING",null);
                    message=objective+"\n\nCORE VALIDATION FEEDBACK (your previous deliverable was not accepted and was not shown to the user):\n"+validation.guidance()
                        +"\nPrevious deliverable (for reference only):\n"+result.substring(0,Math.min(result.length(),2000));
                    continue;
                }
                if(!validation.acceptable())throw new IncompleteTaskException(validation.status().name()+": "+String.join("; ",validation.reasons()),result);
            }
            synchronized(this){
                if(!entry.instructions.isEmpty()){message="Continue the task with these additional authenticated user instructions:\n"+String.join("\n",entry.instructions);entry.instructions.clear();continue;}
                entry.acceptingInstructions=false;
                return result;
            }
        }
    }
    private Map<String,Object> deliverableContract(String owner,String taskId){
        synchronized(this){return history.find(owner,"deliverable-contract",taskId).map(d->readMap(d.body())).orElse(Map.of());}
    }
    private ChatRequest workerRequest(Entry entry,String message){
        String conversation=entry.task.executionConversationId()==null?"companion-"+entry.task.taskId():entry.task.executionConversationId();
        if(entry.submission!=null){
            String snapshotKey=entry.task.conversationId()+"/"+entry.submission.request().parentRequestId();
            var snapshot=history.find(entry.owner,"main-conversation-context",snapshotKey);
            if(snapshot.isPresent())try{
                for(var reference:mapper.readTree(snapshot.get().body()).path("referenceData"))if(reference.path("source").asText().equals("current-request-environment")){
                    var data=mapper.readTree(reference.path("text").asText());
                    return new ChatRequest(conversation,message,Instant.now(),null,List.of(),data.path("activeCodingWorkspaceId").asText(""),data.path("activeCodingWorkspaceName").asText(""),data.path("activeCodingWorkspaceHost").asText(""),data.path("workingDirectory").asText(""));
                }
            }catch(com.fasterxml.jackson.core.JsonProcessingException failure){throw new IllegalStateException("Cannot restore worker execution context",failure);}
        }
        return new ChatRequest(conversation,message);
    }

    public synchronized Task instruct(String owner,String id,String message){
        Entry e=owned(owner,id);
        if(!e.acceptingInstructions||!Set.of("QUEUED","RUNNING","RETRYING","WAITING_FOR_AUTHORIZATION").contains(e.task.state()))throw new ResponseStatusException(HttpStatus.CONFLICT,"Task is no longer accepting instructions");
        if(message==null||message.isBlank()||message.length()>4000)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Instruction must contain 1..4000 characters");
        if(e.instructions.size()>=16)throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Instruction mailbox full");
        e.instructions.add(message);publish(owner,"task.instruction.accepted",id,Map.of("taskId",id,"delivery","NEXT_MODEL_ROUND"));return e.task;
    }
    private synchronized List<String> drainInstructions(String owner,String id){Entry e=owned(owner,id);var items=List.copyOf(e.instructions);e.instructions.clear();return items;}
    public synchronized List<Task> list(String owner) { return tasks.values().stream().filter(e->e.owner.equals(owner)).map(e->e.task).sorted(Comparator.comparing(Task::createdAt).reversed()).toList(); }
    private Entry owned(String owner,String id) { Entry e=tasks.get(id); if(e==null || !e.owner.equals(owner)) throw new ResponseStatusException(HttpStatus.NOT_FOUND); return e; }
    public synchronized Task get(String owner,String id) { return owned(owner,id).task; }
    public synchronized Map<String,Object> wire(String owner,Task task){owned(owner,task.taskId());var value=mapper.convertValue(task,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});value.putAll(info(owner,task.taskId()));if(owned(owner,task.taskId()).coordinator)value.put("role","CONVERSATION");value.put("lifecycleState",task.state());value.put("agentState",switch(task.state()){case "WAITING","QUEUED"->"PENDING";case "PARTIALLY_COMPLETED","TIMED_OUT"->"FAILED";case "CANCEL_REQUESTED","WAITING_FOR_AUTHORIZATION"->"RUNNING";default->task.state();});value.put("state",switch(task.state()){case "WAITING"->"QUEUED";case "RETRYING","WAITING_FOR_AUTHORIZATION"->"RUNNING";case "PARTIALLY_COMPLETED"->"FAILED";case "SKIPPED"->"CANCELLED";default->task.state();});return value;}
    public synchronized Map<String,Object> info(String owner,String id){var e=owned(owner,id);var result=new LinkedHashMap<String,Object>();result.put("taskId",id);result.put("name",taskName(e));result.put("groupId",groupId(e));result.put("dependsOn",e.submission==null?List.of():e.submission.request().dependsOn());result.put("resultRef","/api/v1/companion/tasks/"+id+"/result");result.put("coordinator",e.coordinator);result.put("executionRole",e.coordinator?"COORDINATOR":"WORKER");result.put("countsAsWorker",!e.coordinator);result.put("agentId",e.coordinator?null:id);result.put("requestId",e.submission==null? id:Objects.toString(e.submission.request().parentRequestId(),id));result.put("idempotencyKey",history.find(owner,"task-identity",id).map(d->readMap(d.body()).get("idempotencyKey")).orElse(id));if(e.coordinator){result.put("rootTaskId",id);result.put("parentTaskId",null);result.put("groupState",groupState(e));var root=roots.get(id);if(root!=null){result.put("expectedAgents",root.expectedAgents());result.put("sealed",root.sealed());result.put("agentTaskIds",tasks.values().stream().filter(child->child.scope!=null&&child.scope.rootTaskId().equals(id)).map(child->child.task.taskId()).sorted().toList());String deliveryId="task-group/"+root.groupId();result.put("aggregationState",history.find(owner,"task-delivery",deliveryId).isPresent()?"DELIVERED":history.find(owner,"task-synthesis",deliveryId).isPresent()?"PREPARED":history.find(owner,"task-stream",deliveryId).isPresent()?"STREAMING":TERMINAL.contains(e.task.state())?e.task.state():"WAITING");}}if(e.scope!=null){result.put("rootTaskId",e.scope.rootTaskId());result.put("parentTaskId",e.scope.parentTaskId());result.put("tools",e.scope.tools());}history.find(owner,"agent-telemetry",id).ifPresent(d->result.put("telemetry",readMap(d.body())));history.find(owner,"deliverable-validation",id).ifPresent(d->result.put("validation",readMap(d.body())));result.put("attempts",history.documents(owner,"agent-telemetry-history",id+"/").stream().map(d->readMap(d.body())).toList());return result;}
    private Map<String,Object> readMap(String json){try{return mapper.readValue(json,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});}catch(Exception e){throw new IllegalStateException(e);}}
    public synchronized Task cancel(String owner,String id) {
        Entry e=owned(owner,id);
        if(e.coordinator)for(var child:List.copyOf(tasks.values()))if(child.owner.equals(owner)&&child.scope!=null&&child.scope.rootTaskId().equals(id))cancel(owner,child.task.taskId());
        if(!TERMINAL.contains(e.task.state()) && !e.task.state().equals("CANCEL_REQUESTED")) {
            change(e,"CANCEL_REQUESTED",null,null);
            if(e.runner==null) { workers.remove(e); change(e,"CANCELLED",null,null); if(e.alarm!=null)e.alarm.cancel(false); }
            else e.runner.interrupt();
        }
        return e.task;
    }
    private synchronized void expire(Entry e) {
        if(TERMINAL.contains(e.task.state())) return;
        e.timeout=true;
        if(e.runner==null) { workers.remove(e); change(e,"TIMED_OUT",null,null); }
        else { if(!e.task.state().equals("CANCEL_REQUESTED")) change(e,"CANCEL_REQUESTED",null,null); e.runner.interrupt(); }
    }
    private synchronized void executionStatus(Entry e,String state,String detail){if(Set.of("RUNNING","RETRYING","WAITING_FOR_AUTHORIZATION").contains(e.task.state())&&Set.of("RUNNING","RETRYING","WAITING_FOR_AUTHORIZATION").contains(state)&&!e.task.state().equals(state))change(e,state,null,detail);}
    private void change(Entry e,String state,String result,String error) {
        if(TERMINAL.contains(e.task.state()))return;
        Task t=e.task; Task next=new Task(t.taskId(),t.role(),state,t.priority(),null,t.createdAt(),Instant.now(),result,error,t.conversationId(),t.executionConversationId());
        persist(e.owner,next);e.task=next;
        // Compensate blocking consent inside the existing pool, so even a one-worker queue can
        // continue independent tasks. Never resubmit or duplicate the suspended Entry.
        int desired=Math.min(128,workerConcurrency+(int)tasks.values().stream().filter(entry->entry.task.state().equals("WAITING_FOR_AUTHORIZATION")).count());
        if(desired>workers.getCorePoolSize()){workers.setMaximumPoolSize(desired);workers.setCorePoolSize(desired);workers.prestartAllCoreThreads();}
        else if(desired<workers.getCorePoolSize()){workers.setCorePoolSize(desired);workers.setMaximumPoolSize(desired);}
        if(plans!=null)plans.taskState(e.owner,next.taskId(),state,false);
        updateParentPlan(e,state,error);
        if(e.scope!=null)publishGroupState(tasks.get(e.scope.rootTaskId()));else if(e.coordinator)publishGroupState(e);
        emit(e,"task."+switch(state){case "RUNNING"->"started";case "CANCEL_REQUESTED"->"cancel_requested";default->state.toLowerCase(Locale.ROOT);});
        if(TERMINAL.contains(state)&&e.coordinator&&e.submission!=null)history.delete(e.owner,"main-conversation-context",e.task.conversationId()+"/"+e.submission.request().parentRequestId());
        if(TERMINAL.contains(state)&&!closed)continuations.execute(this::processCompletions);
    }
    private void updateParentPlan(Entry e,String state,String error){
        if(plans==null||e.scope==null)return;var root=roots.get(e.scope.rootTaskId());if(root==null)return;String stepId=root.steps().get(e.task.taskId());if(stepId==null)return;
        var p=plans.find(e.owner,root.taskId()).orElse(null);if(p==null||!p.status().equals("ACTIVE"))return;var step=p.steps().stream().filter(s->s.stepId().equals(stepId)).findFirst().orElseThrow();
        if(Set.of("COMPLETED","FAILED","SKIPPED","CANCELLED").contains(step.status()))return;
        if(state.equals("RUNNING")&&step.status().equals("PENDING"))plans.update(e.owner,root.taskId(),p.revision(),stepId,"IN_PROGRESS",null,null,null);
        else if(state.equals("RETRYING")&&step.status().equals("IN_PROGRESS"))plans.update(e.owner,root.taskId(),p.revision(),stepId,"RETRYING",null,error,null);
        else if(state.equals("RUNNING")&&step.status().equals("RETRYING"))plans.update(e.owner,root.taskId(),p.revision(),stepId,"IN_PROGRESS",null,null,null);
        else if(TERMINAL.contains(state)){
            if(state.equals("COMPLETED")){if(step.status().equals("PENDING"))p=plans.update(e.owner,root.taskId(),p.revision(),stepId,"IN_PROGRESS",null,null,null);var evidence=plans.recordEvidence(e.owner,root.taskId(),"agent",e.task.taskId(),true);plans.update(e.owner,root.taskId(),p.revision(),stepId,"COMPLETED","Zweryfikowano zapis wyniku agenta",null,evidence.evidenceRef());}
            else plans.update(e.owner,root.taskId(),p.revision(),stepId,step.status().equals("PENDING")?"SKIPPED":state.equals("CANCELLED")?"CANCELLED":"FAILED","Agent zakończył pracę bez pełnego wyniku",error,null);
        }
    }
    private void emit(Entry e,String type) {
        var payload=wire(e.owner,e.task);
        publish(e.owner,type,e.task.taskId(),payload);
        String kind=switch(type){case "task.created"->"ACKNOWLEDGMENT";case "task.started"->"PROGRESS";case "task.completed"->"COMPLETED";case "task.failed","task.partially_completed"->"FAILED";default->null;};
        if(announcements!=null && kind!=null && e.scope==null && !e.coordinator) {
            Task snapshot=e.task;
            announcements.generate(e.owner,snapshot,kind,text->{synchronized(CompanionTasks.this){
                if(!e.task.state().equals(snapshot.state()))return;
                publish(e.owner,"assistant.task.announcement",snapshot.taskId(),Map.of("taskId",snapshot.taskId(),"kind",kind,"state",snapshot.state(),"text",text));
            }});
        }
    }
    public synchronized Replay replay(String owner,long after) {
        long last=sequences.getOrDefault(owner,0L); var log=events.getOrDefault(owner,new ArrayDeque<>());
        if(history.durable()&&after>=0&&after<=last){var durable=history.documents(owner,"event","").stream().map(d->decode(d.body(),Event.class)).filter(e->e.sequence()>after).sorted(Comparator.comparingLong(Event::sequence)).toList();long expected=after+1;for(var event:durable)if(event.sequence()!=expected++)return new Replay(true,List.of(),last);return new Replay(false,durable,last);}
        boolean reset=after<0 || after>last || (!log.isEmpty() && after<log.getFirst().sequence()-1);
        var tail=log.stream().filter(e->e.sequence()>after).toList();long expected=after+1;for(var event:tail){if(event.sequence()!=expected++)reset=true;}
        return new Replay(reset,reset?List.of():tail,last);
    }
    /** Compact owner/conversation observation; task names and goals remain untrusted data. */
    public synchronized Map<String,Object> conversationState(String owner,String conversation){
        var relevant=tasks.values().stream().filter(e->e.owner.equals(owner)&&Objects.equals(e.task.conversationId(),conversation)).toList();
        var latest=relevant.stream().filter(e->e.coordinator&&TERMINAL.contains(e.task.state())).max(Comparator.comparing(e->e.task.updatedAt())).map(e->e.task.taskId()).orElse("");
        var rows=new ArrayList<Map<String,Object>>();
        for(var e:relevant){String root=e.coordinator?e.task.taskId():e.scope==null?e.task.taskId():e.scope.rootTaskId();var parent=tasks.get(root);
            if(parent!=null&&TERMINAL.contains(parent.task.state())&&!root.equals(latest))continue;
            var row=new LinkedHashMap<String,Object>();row.put("taskId",e.task.taskId());row.put("rootTaskId",root);row.put("groupId",groupId(e));row.put("name",taskName(e));row.put("goal",e.submission==null?"":com.jarvis.common.ai.ModelContextBudget.referenceExcerpt(e.submission.request().message(),600));row.put("state",e.task.state());row.put("coordinator",e.coordinator);row.put("resultAvailable",e.task.result()!=null&&!e.task.result().isBlank());row.put("error",Objects.toString(e.task.error(),""));row.put("updatedAt",e.task.updatedAt());
            if(e.coordinator)row.put("groupState",groupState(e));
            if(plans!=null)plans.find(owner,e.task.taskId()).ifPresent(plan->row.put("steps",plan.steps().stream().map(step->Map.of("title",step.title(),"state",step.status())).toList()));rows.add(row);
        }
        var observation=new LinkedHashMap<String,Object>();observation.put("observedAt",Instant.now());observation.put("conversationId",conversation);observation.put("tasks",rows);if(resourceTelemetry!=null)observation.put("resources",resourceTelemetry.snapshot());if(gateway!=null)observation.put("inference",gateway.snapshot(owner));return observation;
    }
    private void publishGroupState(Entry root){
        if(root==null||!root.coordinator)return;String state=groupState(root);
        if(history.find(root.owner,"task-group-state",root.task.taskId()).map(CompanionDocumentStore.Document::body).filter(state::equals).isPresent())return;
        history.put(new CompanionDocumentStore.Document(root.owner,"task-group-state",root.task.taskId(),state,Instant.now()));
        publish(root.owner,"task.group.updated",root.task.taskId(),wire(root.owner,root.task));
    }
    private String groupState(Entry root){
        if(TERMINAL.contains(root.task.state())||root.task.state().equals("CANCEL_REQUESTED"))return root.task.state();
        String id="task-group/"+groupId(root);if(history.find(root.owner,"task-stream",id).isPresent()||history.find(root.owner,"task-synthesis",id).isPresent())return "AGGREGATING";
        var children=tasks.values().stream().filter(e->e.scope!=null&&e.scope.rootTaskId().equals(root.task.taskId())).toList();
        if(children.isEmpty())return "ACCEPTED";
        if(children.stream().allMatch(e->TERMINAL.contains(e.task.state())))return "AGGREGATING";
        if(children.stream().anyMatch(e->Set.of("RUNNING","RETRYING","CANCEL_REQUESTED","WAITING_FOR_AUTHORIZATION").contains(e.task.state())))return "RUNNING";
        if(children.stream().anyMatch(e->e.task.state().equals("QUEUED")))return "QUEUED";
        return "WAITING_FOR_DEPENDENCIES";
    }
    public synchronized Map<String,Object> state(String owner) {
        purgeHistory();
        List<Task> list=list(owner);
        List<DynamicPlan> currentPlans=plans==null?List.of():list.stream().map(t->plans.find(owner,t.taskId())).flatMap(Optional::stream).toList();
        var snapshot=new LinkedHashMap<String,Object>(Map.of("plans",currentPlans.stream().map(this::wirePlan).toList(),"contractVersion",VERSION,"serverInstanceId",serverInstanceId,"latestSequence",sequences.getOrDefault(owner,0L),"tasks",list.stream().map(t->wire(owner,t)).toList(),"activeProcesses",list.stream().filter(t->!TERMINAL.contains(t.state())&&!owned(owner,t.taskId()).coordinator).count(),"metrics",metrics(owner),"deliveries",history.documents(owner,"task-delivery","").stream().map(d->decode(d.body(),Delivery.class)).toList(),"taskInfo",list.stream().map(t->info(owner,t.taskId())).toList(),"streams",activeStreams(owner)));
        snapshot.put("presentations",history.documents(owner,"response-presentation","").stream().map(d->readMap(d.body())).toList());return snapshot;
    }
    private List<Map<String,Object>> activeStreams(String owner){
        var result=new ArrayList<Map<String,Object>>();
        for(var root:roots.values()){
            var parent=tasks.get(root.taskId());if(parent==null||!parent.owner.equals(owner)||TERMINAL.contains(parent.task.state()))continue;
            String id="task-group/"+root.groupId();history.find(owner,"task-stream",id).ifPresent(document->{var checkpoint=readMap(document.body());result.add(Map.of("messageId",TaskResultDelivery.messageId(owner,parent.task.conversationId(),id).toString(),"conversationId",parent.task.conversationId(),"requestId",id,"taskId",root.taskId(),"text",checkpoint.get("text"),"index",checkpoint.get("chunks"),"persisted",false));});
        }
        return result;
    }
    private String taskName(Entry e){return e.submission==null?e.task.role():e.submission.name();}
    private String groupId(Entry e){return e.submission==null?e.task.taskId():e.submission.groupId();}

    /** Terminal task rows are the durable outbox. Receipts follow idempotent conversation writes. */
    void processCompletions(){
        if(!delivering.compareAndSet(false,true))return;
        try{
            List<Entry> ready;
            synchronized(this){
                if(closed)return;
                for(var waiting:List.copyOf(tasks.values()))if(waiting.task.state().equals("WAITING")&&waiting.submission!=null){
                    var dependencies=waiting.submission.request().dependsOn().stream().map(id->tasks.get(id)).toList();
                    if(dependencies.stream().anyMatch(d->d==null||TERMINAL.contains(d.task.state())&&!d.task.state().equals("COMPLETED")))change(waiting,waiting.scope==null?"FAILED":"SKIPPED",null,"DEPENDENCY_FAILED: required task has no complete result");
                    else if(dependencies.stream().allMatch(d->d.task.state().equals("COMPLETED"))){change(waiting,"QUEUED",null,null);workers.execute(waiting);}
                }
                if(!historyReady||resultDelivery==null)return;
                ready=tasks.values().stream().filter(e->!e.coordinator&&e.scope==null&&TERMINAL.contains(e.task.state())&&e.task.conversationId()!=null).toList();
            }
            for(var e:ready){
                try{
                String id="task-result/"+e.task.taskId();
                if(history.find(e.owner,"task-delivery",id).isEmpty()){
                    String text=history.find(e.owner,"task-synthesis",id).map(CompanionDocumentStore.Document::body).orElse(null);
                    if(text==null){try{String[] generated={null};com.jarvis.common.companion.TaskExecutionContext.run(e.task.taskId(),()->generated[0]=resultDelivery.synthesize(e.owner,e.task.conversationId(),"Task outcome ["+e.task.state()+"]: "+Objects.toString(e.task.result(),"")+"; error="+Objects.toString(e.task.error(),"")));text=Objects.requireNonNull(generated[0]);if(text.isBlank())throw new IllegalStateException("Empty main-agent response");}catch(Exception failure){text="Nie udało się przygotować odpowiedzi głównego J.A.R.V.I.S. Wynik i status zadania są zapisane w jego szczegółach.";}history.put(new CompanionDocumentStore.Document(e.owner,"task-synthesis",id,text,Instant.now()));}
                    deliver(e,id,"RESULT",text);
                }
                List<Entry> group;
                synchronized(this){group=tasks.values().stream().filter(t->t.owner.equals(e.owner)&&Objects.equals(t.task.conversationId(),e.task.conversationId())&&groupId(t).equals(groupId(e))).toList();}
                if(e.scope==null&&group.size()>1&&group.stream().allMatch(t->TERMINAL.contains(t.task.state())&&history.find(t.owner,"task-delivery","task-result/"+t.task.taskId()).isPresent())){
                    String finalId="task-group/"+groupId(e);
                    if(history.find(e.owner,"task-delivery",finalId).isEmpty()){
                        String synthesis=history.find(e.owner,"task-synthesis",finalId).map(CompanionDocumentStore.Document::body).orElse(null);
                        if(synthesis==null){
                            StringBuilder evidence=new StringBuilder();int allowance=Math.max(80,com.jarvis.common.ai.ModelContextBudget.scaled(12000,inferenceControl)/group.size());
                            for(var child:group){String result=Objects.toString(child.task.result(),"Brak wyniku");evidence.append(taskName(child)).append(" [").append(child.task.state()).append("] ").append(Objects.toString(child.task.error(),"")).append('\n').append(result,0,Math.min(result.length(),allowance)).append(result.length()>allowance?" [fragment; pełny materiał w załączonej treści]":"").append('\n');}
                            try{synthesis=resultDelivery.synthesize(e.owner,e.task.conversationId(),evidence.toString());}
                            catch(Exception failure){LOG.warn("Main-model synthesis unavailable; delivering all exact results",failure);synthesis="Synteza modelowa jest niedostępna. Poniżej zachowano wszystkie wyniki i informacje o błędach.";}
                            history.put(new CompanionDocumentStore.Document(e.owner,"task-synthesis",finalId,synthesis,Instant.now()));
                        }
                        deliver(e,finalId,"AGGREGATE",synthesis);
                    }
                }
                }catch(Exception failure){LOG.error("Delivery deferred for task {}; other results remain eligible",e.task.taskId(),failure);}
            }
            processOrchestrations();
        }catch(Exception failure){LOG.error("Autonomous task delivery deferred; durable task results retained",failure);}
        finally{delivering.set(false);}
    }
    private boolean deliver(Entry e,String id,String kind,String text){
        var delivery=new Delivery(TaskResultDelivery.messageId(e.owner,e.task.conversationId(),id).toString(),e.task.conversationId(),e.task.taskId(),kind,text,Instant.now(),id,groupId(e));
        Map<String,Object> components=Map.of();try{if(presentations!=null&&kind.equals("AGGREGATE"))components=presentations.prepare(e.owner,e.task.taskId(),delivery.conversationId(),id,delivery.messageId(),text);}catch(RuntimeException optionalFailure){LOG.warn("Optional components unavailable; canonical text delivery continues",optionalFailure);}
        var status=resultDelivery.deliver(e.owner,delivery.conversationId(),id,text,delivery.createdAt());
        if(status==TaskResultDelivery.Status.BUSY)return false;
        synchronized(this){
            if(!tasks.containsKey(e.task.taskId()))return false;
            history.put(document(e.owner,"task-delivery",id,delivery));
            if(status==TaskResultDelivery.Status.DELIVERED){var payload=mapper.convertValue(delivery,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});payload.put("voicePolicy","INHERIT_DEFER_UNTIL_IDLE");payload.put("interruptActiveConversation",false);publish(e.owner,"assistant.message.created",e.task.taskId(),payload);if(!components.isEmpty())publish(e.owner,"assistant.message.components",e.task.taskId(),components);}
        }
        return true;
    }
    /** Deterministic degradation: retain validated successful deliverables when synthesis fails. */
    private String partialEvidence(List<Entry> children){
        // The header claims missing parts only when some agent really did not complete.
        boolean complete=!children.isEmpty()&&children.stream().allMatch(c->c.task.state().equals("COMPLETED"));
        var text=new StringBuilder(complete?"":"\nNie udało się przygotować pełnej odpowiedzi. Dostępne potwierdzone wyniki:\n");
        boolean any=false;
        for(var child:children){
            String value=Objects.toString(child.task.result(),"").strip();
            if(!child.task.state().equals("COMPLETED")||value.isBlank()||value.startsWith("{")||value.startsWith("["))continue;
            text.append("\n").append(value.substring(0,Math.min(value.length(),1600))).append("\n");any=true;
        }
        if(!any)text.append("Nie uzyskano danych wystarczających do odpowiedzi.\n");
        if(!complete)text.append("Pozostałe części wymagają dostępnego źródła lub ponownego sprawdzenia. Pełne wyniki są zachowane w szczegółach zadań.");
        return text.toString().strip();
    }
    private Map<String,Object> recoverySummary(Entry child){
        var recorded=history.documents(child.owner,"event","").stream().map(d->decode(d.body(),Event.class))
                .filter(event->child.task.taskId().equals(event.taskId())).toList();
        return Map.of("retryTransitions",recorded.stream().filter(e->e.type().equals("task.retrying")).count(),
                "failedToolCalls",recorded.stream().filter(e->e.type().equals("agent.tool.failed")).count());
    }
    private void processOrchestrations(){
        List<Root> current;synchronized(this){current=List.copyOf(roots.values());}
        for(var root:current){
            try{
                Entry parent;List<Entry> children;synchronized(this){parent=tasks.get(root.taskId());if(parent==null||TERMINAL.contains(parent.task.state()))continue;children=tasks.values().stream().filter(e->e.scope!=null&&e.scope.rootTaskId().equals(root.taskId())).toList();}
                if(!root.sealed()||children.stream().anyMatch(e->!TERMINAL.contains(e.task.state())))continue;
                String id="task-group/"+root.groupId();String result=history.find(parent.owner,"task-synthesis",id).map(CompanionDocumentStore.Document::body).orElse(null);
                // Verify completeness first; a gap starts one bounded follow-up round and synthesis waits for it.
                if(result==null&&!coverageSettled(parent,root,children))continue;
                if(result==null){
                    var previous=history.find(parent.owner,"task-stream",id).map(d->readMap(d.body())).orElse(Map.of());
                    var streamed=new StringBuilder(Objects.toString(previous.get("text"),""));var fragments=new java.util.concurrent.atomic.AtomicInteger(((Number)previous.getOrDefault("chunks",0)).intValue());var generationStarted=System.nanoTime();
                    boolean hold=holdResults(children);
                    java.util.function.Consumer<String> visible=hold?chunk->{if(chunk!=null)streamed.append(chunk);}:chunk->{if(chunk==null||chunk.isEmpty())return;streamed.append(chunk);history.put(document(parent.owner,"task-stream",id,Map.of("text",streamed.toString(),"chunks",fragments.get()+1)));var payload=new LinkedHashMap<String,Object>();payload.put("messageId",TaskResultDelivery.messageId(parent.owner,parent.task.conversationId(),id).toString());payload.put("conversationId",parent.task.conversationId());payload.put("requestId",id);payload.put("taskId",root.taskId());payload.put("text",chunk);payload.put("index",fragments.incrementAndGet());payload.put("elapsedMs",(System.nanoTime()-generationStarted)/1_000_000);payload.put("persisted",false);record(parent.owner,"assistant.message.delta",root.taskId(),payload);};
                    var evidence=new StringBuilder();var outcomes=new ArrayList<Map<String,Object>>();var fullOutcomes=new ArrayList<Map<String,Object>>();int limit=Math.max(100,com.jarvis.common.ai.ModelContextBudget.scaled(12000,inferenceControl)/Math.max(1,children.size()));
                    for(var child:children){var item=new LinkedHashMap<String,Object>();String value=Objects.toString(child.task.result(),"");item.put("taskId",child.task.taskId());item.put("name",taskName(child));if(history.find(child.owner,"coverage-followup",child.task.taskId()).isPresent())item.put("purpose","GAP_INVESTIGATION");item.put("state",child.task.state());item.put("result",value.substring(0,Math.min(value.length(),limit)));item.put("truncated",value.length()>limit);item.put("error",child.task.error());item.put("recovery",recoverySummary(child));item.put("resultRef","/api/v1/companion/tasks/"+child.task.taskId()+"/result");item.put("evidence",history.documents(child.owner,"evidence",child.task.taskId()+"/").stream().map(d->readMap(d.body())).toList());
                        item.put("validation",history.find(child.owner,"deliverable-validation",child.task.taskId()).map(d->readMap(d.body())).orElse(Map.of("status","NOT_APPLICABLE")));
                        var sources=com.jarvis.tools.runtime.SourceEvidenceLedger.sources(com.jarvis.tools.runtime.SourceEvidenceLedger.rows(history,child.owner,child.task.taskId()));
                        item.put("sources",sources.stream().filter(s->"PAGE_READ".equals(s.get("verification"))).findAny().isPresent()?sources.stream().filter(s->"PAGE_READ".equals(s.get("verification"))).limit(8).toList():sources.stream().limit(5).toList());
                        outcomes.add(item);var full=new LinkedHashMap<String,Object>(item);full.put("result",value);full.put("truncated",false);fullOutcomes.add(full);}
                    var envelope=new LinkedHashMap<String,Object>();envelope.put("originalRequest",parent.submission.request().message());
                    var rootContract=history.find(parent.owner,"deliverable-contract",root.taskId()).map(d->readMap(d.body())).orElse(Map.of());
                    if(!String.valueOf(rootContract.getOrDefault("resolvedIntent","")).isBlank())envelope.put("resolvedIntent",rootContract.get("resolvedIntent"));
                    if(rootContract.containsKey("relation"))envelope.put("relation",rootContract.get("relation"));
                    envelope.put("outcomes",outcomes);envelope.put("allExpectedAgentsRegistered",children.size()>=root.expectedAgents());
                    history.find(parent.owner,"coverage-verification",root.taskId()).ifPresent(d->envelope.put("coverage",readMap(d.body()).get("report")));
                    evidence.append(mapper.writeValueAsString(envelope));
                    if(!hold)record(parent.owner,"assistant.message.generation.started",root.taskId(),Map.of("conversationId",parent.task.conversationId(),"requestId",id,"taskId",root.taskId(),"agentId",root.taskId(),"messageId",TaskResultDelivery.messageId(parent.owner,parent.task.conversationId(),id).toString(),"role","MAIN_CONVERSATION"));
                    String synthesis;try{if(!previous.isEmpty())throw new IllegalStateException("Recovered interrupted synthesis; preserving the visible prefix instead of regenerating it");String[] generated={null};var started=Instant.now();AgentScope.run(new AgentScope.Scope(root.taskId(),root.taskId(),0,Set.of(),true),()->{try{generated[0]=outcomes.stream().anyMatch(o->Boolean.TRUE.equals(o.get("truncated")))&&fullOutcomes.size()>1?synthesizeSections(parent,envelope,fullOutcomes,visible):resultDelivery.synthesize(parent.owner,parent.task.conversationId(),evidence.toString(),visible);}finally{history.put(document(parent.owner,"agent-telemetry",root.taskId(),Map.of("taskId",root.taskId(),"startedAt",started,"finishedAt",Instant.now(),"phase","AGGREGATION","tokens",AgentScope.measured())));}});synthesis=Objects.requireNonNull(generated[0],"Empty synthesis");if(synthesis.isBlank())throw new IllegalStateException("Empty main-agent response");}catch(Exception failure){
                        LOG.warn("Root synthesis failed (taskId={} cause={}: {} protocolCategory={}); {}",root.taskId(),failure.getClass().getSimpleName(),failure.getMessage(),com.jarvis.common.ai.GenerationProtocolFailure.of(failure).orElse("NONE"),streamed.isEmpty()&&previous.isEmpty()?"retrying with compact context":"exact independent outcomes retained",failure);
                        String recovered=null;
                        // Nothing shown yet: one compact attempt (policy + outcomes, no long prompt/history) before degrading.
                        if(streamed.isEmpty()&&previous.isEmpty()&&!Thread.currentThread().isInterrupted())try{
                            String[] generated={null};AgentScope.run(new AgentScope.Scope(root.taskId(),root.taskId(),0,Set.of(),true),()->generated[0]=resultDelivery.synthesize(parent.owner,parent.task.conversationId(),evidence.toString(),visible,true));
                            if(generated[0]!=null&&!generated[0].isBlank())recovered=generated[0];
                        }catch(Exception compactFailure){LOG.warn("Compact root synthesis failed (taskId={} cause={}: {})",root.taskId(),compactFailure.getClass().getSimpleName(),compactFailure.getMessage(),compactFailure);}
                        if(recovered!=null)synthesis=recovered;
                        else{history.put(document(parent.owner,"task-synthesis-status",id,Map.of("state","PARTIAL","reason","AGGREGATION_FAILED")));synthesis=streamed+partialEvidence(children);}
                    }
                    result=synthesis;
                    history.put(new CompanionDocumentStore.Document(parent.owner,"task-synthesis",id,result,Instant.now()));
                    {
                        if(!result.startsWith(streamed.toString()))throw new IllegalStateException("Aggregate stream differs from final result");
                        visible.accept(result.substring(streamed.length()));
                        if(!hold)record(parent.owner,"assistant.message.generation.finished",root.taskId(),Map.of("messageId",TaskResultDelivery.messageId(parent.owner,parent.task.conversationId(),id).toString(),"conversationId",parent.task.conversationId(),"requestId",id,"generationCompletedMs",(System.nanoTime()-generationStarted)/1_000_000,"answerChunks",fragments.get(),"characters",result.length()));
                    }
                }
                if((holdResults(children)?offer(parent,root,id):deliver(parent,id,"AGGREGATE",result)))synchronized(this){boolean complete=history.find(parent.owner,"task-synthesis-status",id).isEmpty()&&children.size()>=root.expectedAgents()&&!children.isEmpty()&&children.stream().allMatch(c->c.task.state().equals("COMPLETED"));if(complete&&plans!=null)complete=plans.verifiedComplete(parent.owner,parent.task.taskId());boolean partial=children.stream().anyMatch(c->c.task.result()!=null&&!c.task.result().isBlank());change(parent,complete?"COMPLETED":partial?"PARTIALLY_COMPLETED":"FAILED",result,complete?null:"Co najmniej jeden agent nie spełnił celu");}
            }catch(Exception failure){LOG.error("Root aggregation deferred; durable state retained",failure);}
        }
    }
    /**
     * Coordinator verification after all workers finished: every requested item covered? Gaps start one bounded
     * follow-up round in the same group (obtain the item, or establish with sources why it is unavailable).
     * @return true when synthesis may proceed now
     */
    private boolean coverageSettled(Entry parent,Root root,List<Entry> children){
        if(history.find(parent.owner,"coverage-verification",root.taskId()).isPresent())return true;
        // Cancelled work is the user's decision, not a gap; without a Main Conversation Agent there is no verifier.
        if(resultDelivery==null||parent.task.state().equals("CANCEL_REQUESTED")||children.stream().anyMatch(c->c.task.state().equals("CANCELLED"))){
            history.put(document(parent.owner,"coverage-verification",root.taskId(),Map.of("state","SKIPPED")));return true;}
        var outcomes=new ArrayList<Map<String,Object>>();
        for(var child:children){var item=new LinkedHashMap<String,Object>();item.put("name",taskName(child));item.put("state",child.task.state());item.put("result",Objects.toString(child.task.result(),""));item.put("error",child.task.error());item.put("goal",child.submission==null?"":child.submission.request().message());
            item.put("validation",history.find(child.owner,"deliverable-validation",child.task.taskId()).map(d->readMap(d.body())).orElse(Map.of("status","NOT_APPLICABLE")));outcomes.add(item);}
        var contract=history.find(parent.owner,"deliverable-contract",root.taskId()).map(d->readMap(d.body())).orElse(Map.of());
        String original=parent.submission.request().message();
        String verdict=null;var started=Instant.now();
        if(resultDelivery!=null&&!Thread.currentThread().isInterrupted())try{
            String input=CoverageVerifier.input(original,Objects.toString(contract.get("resolvedIntent"),""),outcomes,com.jarvis.common.ai.ModelContextBudget.scaled(CoverageVerifier.RESULT_EXCERPT,inferenceControl));
            String[] generated={null};AgentScope.run(new AgentScope.Scope(root.taskId(),root.taskId(),0,Set.of(),true),()->generated[0]=resultDelivery.verifyCoverage(parent.owner,parent.task.conversationId(),input));verdict=generated[0];
        }catch(Exception failure){LOG.warn("Coverage verification unavailable (taskId={} cause={}: {}); deterministic checks only",root.taskId(),failure.getClass().getSimpleName(),failure.getMessage());}
        var report=CoverageVerifier.report(verdict,outcomes);
        var admitted=new ArrayList<String>();
        // An action the user ordered (add an event, send a reply) is not a set of facts: a failed action is reported
        // as failed, never split into words and researched on the web (production 2026-12-01 19:12).
        boolean action=Boolean.TRUE.equals(contract.get("actionRequest"))||children.stream().anyMatch(c->c.scope!=null&&!c.scope.replaySafe());
        if(action&&!report.followUps().isEmpty()){report=new CoverageVerifier.Report(report.items(),List.of(),report.source());}
        if(!report.followUps().isEmpty())synchronized(this){
            if(TERMINAL.contains(parent.task.state()))return true;
            for(var followUp:report.followUps())try{
                var reason=report.items().stream().filter(i->i.item().equalsIgnoreCase(followUp.item())).map(CoverageVerifier.Item::reason).findFirst().orElse("");
                var related=children.stream().filter(c->taskName(c).equalsIgnoreCase(followUp.relatedWorker())).findFirst().orElse(null);
                admitted.add(submitFollowUp(parent,root,followUp,CoverageVerifier.followUpGoal(original,followUp,reason),related).taskId());
            }catch(RuntimeException refused){LOG.warn("Coverage follow-up not admitted (taskId={} item={} cause={})",root.taskId(),followUp.item(),refused.toString());}
        }
        var state=admitted.isEmpty()?(report.complete()?"COMPLETE":"GAPS_UNRESOLVED"):"FOLLOW_UP";
        history.put(document(parent.owner,"coverage-verification",root.taskId(),Map.of("state",state,"report",report.toMap(),"followUpTaskIds",admitted,"startedAt",started,"finishedAt",Instant.now())));
        LOG.info("COVERAGE_VERIFIED rootTaskId={} source={} items={} gaps={} followUps={} state={} verdict=\"{}\"",root.taskId(),report.source(),report.items().size(),report.items().stream().filter(i->!i.status().equals("COVERED")).count(),admitted.size(),state,report.summary());
        if(admitted.isEmpty())return true;
        publishGroupState(parent);
        return false;
    }
    /** One follow-up worker in the coordinator's group: web research plus the tools of the related worker. */
    private synchronized Task submitFollowUp(Entry parent,Root current,CoverageVerifier.FollowUp followUp,String goal,Entry related){
        var root=roots.getOrDefault(current.taskId(),current);
        var tools=new LinkedHashSet<String>(List.of("web__search_web","web__read_web_page","output__read","output__grep","presentation__compose"));
        for(String operation:List.of("create","get","add_step","update_step","reorder","complete"))tools.add("taskplan__"+operation);
        if(related!=null&&related.scope!=null)tools.addAll(related.scope.tools());
        tools.remove("companion__submit");
        String name=("Weryfikacja: "+followUp.item());if(name.length()>120)name=name.substring(0,120);
        String step=null;if(plans!=null){var plan=plans.find(parent.owner,root.taskId()).orElse(null);if(plan!=null){plan=plans.add(parent.owner,root.taskId(),plan.revision(),name,null,plan.steps().size());step=plan.steps().getLast().stepId();}}
        var scope=new AgentScope.Scope(root.taskId(),root.taskId(),1,tools,true);
        String requestId=parent.submission.request().parentRequestId();
        var request=new Request(goal,"TASK",50,null,1,name,List.of(),parent.task.conversationId(),requestId);
        var child=submitInternal(parent.owner,request,parent.task.conversationId(),requestId+"/coverage/"+submissionKey("coverage",followUp.item(),"TASK"),scope,root.groupId());
        history.put(document(parent.owner,"coverage-followup",child.taskId(),Map.of("rootTaskId",root.taskId(),"item",followUp.item())));
        var steps=new LinkedHashMap<>(root.steps());if(step!=null)steps.put(child.taskId(),step);
        var updated=new Root(root.taskId(),root.groupId(),root.expectedAgents()+1,steps,true);roots.put(root.taskId(),updated);history.put(document(parent.owner,"orchestration-root",root.taskId(),updated));
        return child;
    }
    /**
     * Results are verified and prepared, then held: the conversation receives a short offer and the full answer
     * only when the user asks for it ({@link #claimPendingResults}). Off by default outside Spring (unit tests).
     */
    @Value("${jarvis.companion.results.ask-before-delivery:true}") private boolean askBeforeDelivery;
    public void askBeforeDelivery(boolean value){askBeforeDelivery=value;}
    /** Only read-only results are held: the outcome of an action the user ordered (e.g. a calendar event added) is reported at once. */
    private boolean holdResults(List<Entry> children){
        if(!askBeforeDelivery||children.stream().noneMatch(c->"COMPLETED".equals(c.task.state())))return false; // nothing to show: explain the failure now
        if(children.stream().anyMatch(c->c.scope!=null&&!c.scope.replaySafe()))return false;
        var root=children.isEmpty()||children.getFirst().scope==null?null:children.getFirst().scope.rootTaskId();
        return root==null||!Boolean.TRUE.equals(history.find(children.getFirst().owner,"deliverable-contract",root).map(d->readMap(d.body()).get("actionRequest")).orElse(false));
    }
    private boolean offer(Entry parent,Root root,String synthesisId){
        String original=Objects.toString(parent.submission.request().message(),"");
        boolean english=!original.matches("(?s).*[ąćęłńóśźżĄĆĘŁŃÓŚŹŻ].*")&&original.matches("(?is).*\\b(the|and|please|what|show|my|for|is|are|with|check|get)\\b.*");boolean polish=!english;
        var items=new ArrayList<String>();boolean gaps=false;
        var coverage=history.find(parent.owner,"coverage-verification",root.taskId()).map(d->readMap(d.body()).get("report")).orElse(null);
        if(coverage instanceof Map<?,?> report&&report.get("items") instanceof List<?> list)for(Object entry:list)if(entry instanceof Map<?,?> item){items.add(Objects.toString(item.get("item"),""));if(!"COVERED".equals(item.get("status")))gaps=true;}
        if(items.isEmpty())synchronized(this){tasks.values().stream().filter(c->c.scope!=null&&c.scope.rootTaskId().equals(root.taskId())&&!history.find(c.owner,"coverage-followup",c.task.taskId()).isPresent()).forEach(c->items.add(taskName(c)));}
        // Only readable item names ("26?" from a verifier split is noise, production 2026-12-01 21:06).
        String list=String.join(", ",items.stream().filter(i->i.codePoints().filter(Character::isLetter).count()>=3).limit(8).toList());
        String text=polish
            ?"Wyniki są gotowe"+(list.isEmpty()?"":" ("+list+")")+"."+(gaps?" Części nie udało się w pełni ustalić — wyjaśnię to w odpowiedzi.":"")+" Pokazać je teraz?"
            :"Your results are ready"+(list.isEmpty()?"":" ("+list+")")+"."+(gaps?" Some parts could not be fully established; I'll explain in the answer.":"")+" Shall I show them now?";
        String offerId="task-offer/"+root.groupId();
        if(!deliver(parent,offerId,"AGGREGATE_OFFER",text))return false;
        history.put(document(parent.owner,"pending-results",parent.task.conversationId()+"/"+root.taskId(),Map.of("rootTaskId",root.taskId(),"synthesisId",synthesisId,"offerId",offerId,"createdAt",Instant.now())));
        LOG.info("RESULTS_OFFERED rootTaskId={} conversationId={} items={} gaps={}",root.taskId(),parent.task.conversationId(),items.size(),gaps);
        return true;
    }
    /** Whether verified results of this conversation are waiting for the user's request. */
    public synchronized boolean hasPendingResults(String owner,String conversation){return !history.documents(owner,"pending-results",conversation+"/").isEmpty();}
    /**
     * Releases every held result of the conversation as the answer of the user's current turn (no second message,
     * no regeneration). Marks them delivered so nothing delivers them again. Null when nothing is held.
     */
    public synchronized String claimPendingResults(String owner,String conversation,String requestId){
        var pending=new ArrayList<>(history.documents(owner,"pending-results",conversation+"/"));
        if(pending.isEmpty())return null;
        pending.sort(Comparator.comparing(CompanionDocumentStore.Document::updatedAt));
        var answer=new StringBuilder();
        for(var document:pending){
            var value=readMap(document.body());String synthesisId=Objects.toString(value.get("synthesisId"),"");String rootId=Objects.toString(value.get("rootTaskId"),"");
            String text=history.find(owner,"task-synthesis",synthesisId).map(CompanionDocumentStore.Document::body).orElse(null);
            history.delete(owner,"pending-results",document.id());
            if(text==null||text.isBlank())continue;
            if(answer.length()>0)answer.append("\n\n---\n\n");answer.append(text);
            var root=tasks.get(rootId);
            if(root!=null){var delivery=new Delivery(TaskResultDelivery.messageId(owner,conversation,requestId).toString(),conversation,rootId,"AGGREGATE",text,Instant.now(),requestId,groupId(root));history.put(document(owner,"task-delivery",synthesisId,delivery));publishGroupState(root);}
            LOG.info("RESULTS_RELEASED rootTaskId={} conversationId={} requestId={} characters={}",rootId,conversation,requestId,text.length());
        }
        return answer.length()==0?null:answer.toString();
    }
    /**
     * Results that do not fit one generation are never cut: each outcome gets its own synthesis call with its
     * complete result, and the sections form one reply (production 2026-12-01 18:36: "events after #6 omitted").
     */
    private String synthesizeSections(Entry parent,Map<String,Object> envelope,List<Map<String,Object>> outcomes,java.util.function.Consumer<String> visible){
        var reply=new StringBuilder();
        for(int i=0;i<outcomes.size();i++){
            var section=new LinkedHashMap<String,Object>(envelope);
            section.put("outcomes",List.of(outcomes.get(i)));
            section.put("section",Map.of("index",i+1,"of",outcomes.size()));
            if(i>0){visible.accept("\n\n");reply.append("\n\n");}
            String json;try{json=mapper.writeValueAsString(section);}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Cannot encode synthesis section",e);}
            reply.append(resultDelivery.synthesize(parent.owner,parent.task.conversationId(),json,visible));
        }
        LOG.info("SECTIONED_SYNTHESIS rootTaskId={} sections={} characters={}",parent.task.taskId(),outcomes.size(),reply.length());
        return reply.toString();
    }
    public synchronized Map<String,Object> metrics(String owner){
        var own=list(owner);var result=new LinkedHashMap<String,Object>();
        long running=own.stream().filter(t->!owned(owner,t.taskId()).coordinator).filter(t->t.state().equals("RUNNING")||t.state().equals("RETRYING")||t.state().equals("CANCEL_REQUESTED")).count();
        result.put("logicalTaskCount",own.stream().filter(t->!owned(owner,t.taskId()).coordinator).count());result.put("activeWorkerCount",running);result.put("activeCoordinatorCount",own.stream().filter(t->owned(owner,t.taskId()).coordinator&&!TERMINAL.contains(t.state())).count());
        result.put("observedAt",Instant.now());result.put("scope","OWNER");result.put("activeTasks",running);result.put("activeCompanionTasks",running);
        result.put("queuedTasks",own.stream().filter(t->t.state().equals("QUEUED")).count());
        if(activityTracker!=null)result.putAll(activityTracker.snapshot(owner));result.put("activeOperations",result.getOrDefault("activeToolExecutions",0L));
        long coding=((Number)result.getOrDefault("activeCodingTasks",0L)).longValue();
        long coordinators=own.stream().filter(t->owned(owner,t.taskId()).coordinator&&!TERMINAL.contains(t.state())).count();
        long interactive=((Number)result.getOrDefault("activeInteractiveRequests",0L)).longValue();
        result.put("activeOperations",((Number)result.getOrDefault("activeToolExecutions",0L)).longValue()+coordinators+interactive);
        result.put("busy",running+coding+coordinators+interactive>0);result.put("executionState",running+coding+coordinators+interactive>0?"WORKING":"IDLE");
        result.put("activeTasks",running+coding+coordinators+interactive);
        result.put("activeAgents",running+coding+coordinators+((Number)result.getOrDefault("activeSynchronousAgents",0L)).longValue());
        if(gateway!=null)result.putAll(gateway.snapshot(owner));
        if(resourceTelemetry!=null)result.put("resources",resourceTelemetry.snapshot());
        return result;
    }
    @PreDestroy public void close() {
        synchronized(this){closed=true;workers.shutdownNow();timer.shutdownNow();continuations.shutdownNow();}
        try{workers.awaitTermination(5,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}
        try{continuations.awaitTermination(5,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}
    }
}

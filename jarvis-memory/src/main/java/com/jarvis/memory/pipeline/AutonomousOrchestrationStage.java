package com.jarvis.memory.pipeline;
import com.jarvis.common.companion.*;
import com.jarvis.common.auth.CurrentUserContext;
import com.jarvis.memory.conversation.ConversationTitleService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;
import java.util.Map;

@Service @Order(82)
public class AutonomousOrchestrationStage implements PipelineStage {
    private final ObjectProvider<AutonomousOrchestration> orchestrators;
    private final ConversationTitleService titles;
    public AutonomousOrchestrationStage(ObjectProvider<AutonomousOrchestration> orchestrators,ConversationTitleService titles){this.orchestrators=orchestrators;this.titles=titles;}
    public String name(){return "AutonomousOrchestrationStage";}
    public PipelineContext execute(PipelineContext context){
        if(TaskExecutionContext.current()!=null)return context;
        // Binary attachment execution retains its existing context-bearing pipeline.
        // Workspace metadata alone must not disable semantic delegation of unrelated external tasks.
        if(!context.request().attachments().isEmpty()||!context.images().isEmpty())return context;
        var orchestrator=orchestrators.getIfAvailable();if(orchestrator==null)return context;
        // Held results (ask-before-delivery) are released when the user accepts the offer or asks for them.
        try{
            String owner=CurrentUserContext.requiredUserId();
            boolean held=orchestrator.hasPendingResults(owner,context.conversationId());
            if(held)context=context.withMetadata("pendingResultsHeld",true);
            if(held&&ResultsRequest.matches(context.request().message(),lastAssistantIsOffer(context))){
                String results=orchestrator.claimPendingResults(owner,context.conversationId(),context.requestId());
                if(results!=null&&!results.isBlank())return context.withMetadata("semanticOrchestration",true).withMetadata("orchestrationAction","RESULTS")
                    .withMetadata("semanticConversationOnly",true).withMetadata("pendingResultsAnswer",results).withMetadata("toolCallingHandled",true);
            }
        }catch(RuntimeException unavailable){org.slf4j.LoggerFactory.getLogger(getClass()).warn("PENDING_RESULTS_UNAVAILABLE cause={}",unavailable.toString());}
        var references=planningContext(context);
        AutonomousOrchestration.Outcome outcome;
        try { outcome=orchestrator.orchestrate(CurrentUserContext.requiredUserId(),context.conversationId(),context.requestId(),references,context.brain()); }
        catch(RuntimeException failure){
            String message=String.valueOf(failure.getMessage());
            if(Thread.currentThread().isInterrupted() || message.contains("STALE_CONFIGURATION") || message.contains("CANCELLED"))throw failure;
            // Any routing/admission defect (invalid decision after repair, rejected deliverable scope,
            // admission pressure) degrades to an honest conversation-only turn that must not answer
            // factual questions from memory, instead of a generic "Cognitive pipeline failed".
            String code=message.contains("CONTEXT_BUDGET_EXCEEDED")?"CONTEXT_BUDGET_EXCEEDED":message.contains("Semantic decision exhausted bounded attempts")?"INVALID_SEMANTIC_DECISION"
                :failure.getClass().getSimpleName().equals("ResponseStatusException")&&message.contains("429")?"ADMISSION_UNAVAILABLE":"ORCHESTRATION_FAILED";
            Throwable cause=failure.getCause()==null?failure:failure.getCause();
            org.slf4j.LoggerFactory.getLogger(getClass()).warn("SEMANTIC_CLASSIFICATION_FAILED stage={} engine={} model={} code={} cause={}: {} fallback=conversation-only",name(),context.brain().provider(),context.brain().model(),code,cause.getClass().getSimpleName(),cause.getMessage(),failure);
            var failed=context.withMetadata("semanticConversationOnly",true).withMetadata("semanticClassificationFailed",true).withMetadata("semanticFailureCode",code);
            // Capability awareness must not depend on a successful classification: a failed router call
            // says nothing about Gmail, Calendar, weather or exchange availability.
            try{failed=failed.withMetadata("companionState",orchestrator.conversationState(CurrentUserContext.requiredUserId(),context.conversationId()));}
            catch(RuntimeException unavailable){org.slf4j.LoggerFactory.getLogger(getClass()).warn("CAPABILITY_CONTEXT_UNAVAILABLE stage={} cause={}",name(),unavailable.toString());}
            return failed;
        }
        if(outcome.action().equals("LEGACY"))return context;
        var next=context.withMetadata("companionState",orchestrator.conversationState(CurrentUserContext.requiredUserId(),context.conversationId())).withMetadata("orchestrationReferences",references).withMetadata("semanticOrchestration",true).withMetadata("orchestrationAction",outcome.action()).withMetadata("resolvedIntent",outcome.resolvedIntent());
        if(outcome.action().equals("DIRECT"))return next.withMetadata("semanticConversationOnly",true);
        if(outcome.action().equals("CONTROL"))return next.withMetadata("taskControlResult",outcome.answer()).withMetadata("semanticConversationOnly",true);
        if(outcome.action().equals("DELEGATE")){
            if(outcome.rootTaskId()==null||outcome.rootTaskId().isBlank())throw new IllegalStateException("Cannot acknowledge delegation without an admitted taskId");
            return next.withMetadata("delegatedTaskId",outcome.rootTaskId()).withMetadata("semanticConversationOnly",true);
        }
        next=next.withMetadata("nativeSystemPrompt",context.metadata().getOrDefault("conversationSystemPrompt",context.metadata().getOrDefault("nativeSystemPrompt",context.prompt())));
        var toolContext=new java.util.LinkedHashMap<String,Object>();toolContext.put("semanticOrchestration",true);toolContext.put("executionMode",outcome.action());toolContext.put("workflowTools",outcome.tools());if(outcome.firstResponse()!=null)toolContext.put("firstModelResponse",outcome.firstResponse());
        return next.withMetadata("mainModelAction",MainModelActionType.TOOL_REQUEST.name()).withMetadata("toolGoal",outcome.resolvedIntent().isBlank()?context.request().message():outcome.resolvedIntent())
            .withMetadata("toolReason","Semantic model orchestration").withMetadata("toolContext",toolContext);
    }
    private static boolean lastAssistantIsOffer(PipelineContext context){
        var turns=context.conversation();
        for(int i=turns.size()-1;i>=0;i--){var turn=turns.get(i);if(turn.requestId().equals(context.requestId()))continue;if(turn.role()==com.jarvis.common.memory.MessageRole.ASSISTANT)return turn.requestId().startsWith("task-offer/");}
        return false;
    }
    private AutonomousOrchestration.Context planningContext(PipelineContext context){
        var history=new java.util.ArrayList<AutonomousOrchestration.Reference>();var results=new java.util.ArrayList<AutonomousOrchestration.Reference>();
        var recent=context.conversation();
        // Continuation chains ("the same question, but about X" -> "check online" -> "<typo fix>*") need
        // the originating user objective, which can be several turns back. User turns are short and
        // carry the objective; assistant prose is excerpted more tightly to keep routing input compact.
        for(var message:recent.subList(Math.max(0,recent.size()-8),recent.size())){
            if(message.requestId().equals(context.requestId())||message.status()!=com.jarvis.common.memory.ConversationMessageStatus.FINAL)continue;
            int excerpt=message.role()==com.jarvis.common.memory.MessageRole.USER?400:280;
            var reference=new AutonomousOrchestration.Reference("conversation",message.role().name(),message.requestId(),com.jarvis.common.ai.ModelContextBudget.referenceExcerpt(message.content(),excerpt));
            if(message.requestId().startsWith("task-result/")||message.requestId().startsWith("task-group/"))results.add(reference);else history.add(reference);
        }
        String memory=context.memoryContext().context();var memories=memory.isBlank()?java.util.List.<AutonomousOrchestration.Reference>of():java.util.List.of(new AutonomousOrchestration.Reference("memory","REFERENCE","",memory.substring(0,Math.min(600,memory.length()))));
        var environment=new java.util.ArrayList<AutonomousOrchestration.Reference>();
        if(!context.request().workingDirectory().isBlank()||!context.request().activeCodingWorkspaceId().isBlank())try{
            String data=new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of("workingDirectory",context.request().workingDirectory(),"activeCodingWorkspaceId",context.request().activeCodingWorkspaceId(),"activeCodingWorkspaceName",context.request().activeCodingWorkspaceName(),"activeCodingWorkspaceHost",context.request().activeCodingWorkspaceHost()));
            environment.add(new AutonomousOrchestration.Reference("current-request-environment","CONTEXT",context.requestId(),data));
        }catch(com.fasterxml.jackson.core.JsonProcessingException failure){throw new IllegalStateException("Cannot preserve execution context",failure);}
        return new AutonomousOrchestration.Context(context.request().message(),history,memories,results,environment,String.valueOf(context.metadata().getOrDefault("conversationSystemPrompt",context.metadata().getOrDefault("nativeSystemPrompt",context.prompt()))));
    }
}

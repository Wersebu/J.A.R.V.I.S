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
        var references=planningContext(context);
        AutonomousOrchestration.Outcome outcome;
        try { outcome=orchestrator.orchestrate(CurrentUserContext.requiredUserId(),context.conversationId(),context.requestId(),references,context.brain()); }
        catch(RuntimeException failure){
            if(failure.getMessage()==null || !(failure.getMessage().contains("Semantic decision exhausted bounded attempts") || failure.getMessage().contains("CONTEXT_BUDGET_EXCEEDED")))throw failure;
            if(Thread.currentThread().isInterrupted() || (failure.getMessage()!=null && (failure.getMessage().contains("STALE_CONFIGURATION") || failure.getMessage().contains("CANCELLED"))))throw failure;
            org.slf4j.LoggerFactory.getLogger(getClass()).warn("SEMANTIC_CLASSIFICATION_FAILED stage={} engine={} model={} code={} fallback=conversation-only",name(),context.brain().provider(),context.brain().model(),failure.getMessage()!=null&&failure.getMessage().contains("CONTEXT_BUDGET_EXCEEDED")?"CONTEXT_BUDGET_EXCEEDED":"INVALID_SEMANTIC_DECISION");
            return context.withMetadata("semanticConversationOnly",true).withMetadata("semanticClassificationFailed",true);
        }
        if(outcome.action().equals("LEGACY"))return context;
        var next=context.withMetadata("companionState",orchestrator.conversationState(CurrentUserContext.requiredUserId(),context.conversationId())).withMetadata("orchestrationReferences",references).withMetadata("semanticOrchestration",true).withMetadata("orchestrationAction",outcome.action());
        if(outcome.action().equals("DIRECT"))return next.withMetadata("semanticConversationOnly",true);
        if(outcome.action().equals("CONTROL"))return next.withMetadata("taskControlResult",outcome.answer()).withMetadata("semanticConversationOnly",true);
        if(outcome.action().equals("DELEGATE")){
            if(outcome.rootTaskId()==null||outcome.rootTaskId().isBlank())throw new IllegalStateException("Cannot acknowledge delegation without an admitted taskId");
            return next.withMetadata("delegatedTaskId",outcome.rootTaskId()).withMetadata("semanticConversationOnly",true);
        }
        next=next.withMetadata("nativeSystemPrompt",context.metadata().getOrDefault("conversationSystemPrompt",context.metadata().getOrDefault("nativeSystemPrompt",context.prompt())));
        var toolContext=new java.util.LinkedHashMap<String,Object>();toolContext.put("semanticOrchestration",true);toolContext.put("executionMode",outcome.action());toolContext.put("workflowTools",outcome.tools());if(outcome.firstResponse()!=null)toolContext.put("firstModelResponse",outcome.firstResponse());
        return next.withMetadata("mainModelAction",MainModelActionType.TOOL_REQUEST.name()).withMetadata("toolGoal",context.request().message())
            .withMetadata("toolReason","Semantic model orchestration").withMetadata("toolContext",toolContext);
    }
    private AutonomousOrchestration.Context planningContext(PipelineContext context){
        var history=new java.util.ArrayList<AutonomousOrchestration.Reference>();var results=new java.util.ArrayList<AutonomousOrchestration.Reference>();
        var recent=context.conversation();
        for(var message:recent.subList(Math.max(0,recent.size()-4),recent.size())){
            if(message.requestId().equals(context.requestId())||message.status()!=com.jarvis.common.memory.ConversationMessageStatus.FINAL)continue;
            var reference=new AutonomousOrchestration.Reference("conversation",message.role().name(),message.requestId(),com.jarvis.common.ai.ModelContextBudget.referenceExcerpt(message.content(),400));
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

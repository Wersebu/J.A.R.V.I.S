package com.jarvis.common.companion;
import com.jarvis.common.ai.Brain;
import java.util.List;

/** Semantic decisions are model-owned; admission, validation and execution remain Core-owned. */
public interface AutonomousOrchestration {
    record Reference(String source,String role,String requestId,String text) {}
    record Context(String currentMessage,List<Reference> history,List<Reference> memory,List<Reference> agentResults,List<Reference> referenceData,String mainPrompt) {
        public Context(String currentMessage,List<Reference> history,List<Reference> memory,List<Reference> agentResults,List<Reference> referenceData){this(currentMessage,history,memory,agentResults,referenceData,"");}
        public Context {history=List.copyOf(history);memory=List.copyOf(memory);agentResults=List.copyOf(agentResults);referenceData=List.copyOf(referenceData);}
        public static Context current(String message){return new Context(message,List.of(),List.of(),List.of(),List.of());}
    }
    /**
     * @param contract optional structured deliverable contract (resolved intent, required entities,
     *        source policy) used by Core to validate the worker's result; empty for legacy plans
     */
    record Agent(String key,String name,String goal,List<String> tools,List<String> dependsOn,java.util.Map<String,Object> contract) {
        public Agent(String key,String name,String goal,List<String> tools,List<String> dependsOn){this(key,name,goal,tools,dependsOn,java.util.Map.of());}
        public Agent {tools=tools==null?List.of():List.copyOf(tools);dependsOn=dependsOn==null?List.of():List.copyOf(dependsOn);contract=contract==null?java.util.Map.of():java.util.Map.copyOf(contract);}
    }
    record Decision(String action,String answer,List<Agent> agents) {
        public Decision {agents=agents==null?List.of():List.copyOf(agents);}
    }
    /**
     * @param resolvedIntent the router's self-contained interpretation of the current message after
     *        resolving references, corrections and typos against the conversation (may be blank)
     */
    record Outcome(String action,String answer,String rootTaskId,List<String> tools,com.jarvis.common.ai.ModelResponse firstResponse,String resolvedIntent) {
        public Outcome(String action,String answer,String rootTaskId,List<String> tools){this(action,answer,rootTaskId,tools,null,"");}
        public Outcome(String action,String answer,String rootTaskId,List<String> tools,com.jarvis.common.ai.ModelResponse firstResponse){this(action,answer,rootTaskId,tools,firstResponse,"");}
        public Outcome {resolvedIntent=resolvedIntent==null?"":resolvedIntent;}
    }
    default java.util.Map<String,Object> conversationState(String owner,String conversation){return java.util.Map.of();}
    /** Verified group results prepared and held until the user asks for them (ask-before-delivery). */
    default boolean hasPendingResults(String owner,String conversation){return false;}
    /** Releases held results as the answer of the current turn; null when nothing is held. */
    default String claimPendingResults(String owner,String conversation,String requestId){return null;}
    Outcome orchestrate(String owner,String conversation,String requestId,String message,Brain brain);
    default Outcome orchestrate(String owner,String conversation,String requestId,Context context,Brain brain){return orchestrate(owner,conversation,requestId,context.currentMessage(),brain);}
}

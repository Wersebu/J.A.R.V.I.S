package com.jarvis.common.ai;
import java.util.List;
/** Provider-independent context policy for orchestration; does not acquire inference admission. */
public interface InferenceContextPolicy {
    record Selection(List<ModelMessage> messages,List<NativeToolDefinition> tools,int inputBudget,int outputBudget){
        public Selection(List<ModelMessage> messages,List<NativeToolDefinition> tools,int inputBudget){this(messages,tools,inputBudget,0);}
    }
    Selection prepare(Brain brain,AIJobType type,List<ModelMessage> messages,List<NativeToolDefinition> tools);
    default Selection prepareWithSchema(Brain brain,AIJobType type,List<ModelMessage> messages,List<NativeToolDefinition> tools,java.util.Map<String,Object> schema){return prepare(brain,type,messages,tools);}
    int inputBudget(Brain brain,AIJobType type);
}

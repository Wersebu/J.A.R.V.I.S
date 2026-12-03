package com.jarvis.ollama;

import com.jarvis.common.ai.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import java.util.*;

/** Model-aware logical budgets; physical context is constant across operations. */
@Service
public class ContextBudgetService implements InferenceContextPolicy {
    public record Plan(InferenceProfileRegistry.Profile profile, String model, int physical, int modelMax,
                       int input, int output, int margin) {}
    @Autowired(required=false) private com.jarvis.inference.BackendTokenizer tokenizer;
    private final ThreadLocal<Map<String,Object>> nativeSchema=new ThreadLocal<>();
    private org.springframework.beans.factory.ObjectProvider<InferenceControl> engines;
    @Autowired public void engines(org.springframework.beans.factory.ObjectProvider<InferenceControl> value){engines=value;}
    private InferenceControl.Selection activeSelection(){var control=engines==null?null:engines.getIfAvailable();if(control==null)throw new AIProviderException("INFERENCE_UNAVAILABLE");var pinned=InferenceSelectionContext.current();return pinned==null?control.selection():pinned;}
    public int outputReserve(AIJobType type){
        int configured=((Number)activeSelection().parameters().getOrDefault("maxOutputTokens",1024)).intValue();
        return profiles==null?configured:Math.min(configured,profiles.resolve(type).outputTokens());
    }
    private int alternateBudget(AIJobType type){var selected=activeSelection();var control=engines.getIfAvailable();int physical=control.contextPerRequest(selected);int input=physical-outputReserve(type)-256;
        if(profiles!=null)input=Math.min(input,profiles.resolve(type).inputTokens());
        if(input<128)throw new AIProviderException("CONTEXT_BUDGET_EXCEEDED: output and protocol reserve exceed slot");return input;}
    private final AiContextProperties properties;
    private final InferenceProfileRegistry profiles;
    private final ModelMetadataResolver metadata;
    private final ThreadLocal<Plan> current = new ThreadLocal<>();
    private final ObjectMapper mapper = new ObjectMapper();
    /** Compatibility constructor for isolated tests. Production always verifies model metadata. */
    public ContextBudgetService(AiContextProperties properties) { this(properties, null, null); }
    @Autowired
    public ContextBudgetService(AiContextProperties properties, InferenceProfileRegistry profiles, ModelMetadataResolver metadata) {
        this.properties = properties; this.profiles = profiles; this.metadata = metadata;
    }
    public Scope open(Brain brain, AIJobType type) {
        Plan previous = current.get();
        if (profiles == null) return new Scope(previous, null);
        var profile = profiles.resolve(type);
        if(brain.provider().equals("openai")){
            var selection=activeSelection();int physical=engines.getIfAvailable().contextPerRequest(selection);
            int output=((Number)selection.parameters().getOrDefault("maxOutputTokens",8192)).intValue();
            current.set(new Plan(profile,brain.model(),physical,physical,physical-output-512,output,512));
            return new Scope(previous,null);
        }
        String model = !brain.configurationId().isBlank()||profile.model().isBlank() ? brain.model() : profile.model();
        int max = metadata.resolve(model).maxContext();
        int physical = Math.min(profiles.physicalContext(), max);
        int output=profile.outputTokens();
        var control=engines==null?null:engines.getIfAvailable();
        if(control!=null){var selection=activeSelection();if(selection.engine().equals(brain.provider())){
            // A llama.cpp slot is the real per-request window; physical-context-window is Ollama's num_ctx and must not
            // cap it (it held a 32k slot at 24576).
            if(selection.parameters().containsKey("contextSize"))physical=Math.min(max,control.contextPerRequest(selection));
            output=Math.min(output,((Number)selection.parameters().getOrDefault("maxOutputTokens",output)).intValue());
        }}
        int margin = Math.max(256, physical / 20);
        int input = Math.min(profile.inputTokens(), physical - output - margin);
        if (input < 128) throw new OllamaException("CONTEXT_BUDGET_EXCEEDED: output and overhead exceed model/runner limit");
        current.set(new Plan(profile, model, physical, max, input, output, margin));
        return new Scope(previous, InferenceSettingsContext.open(new InferenceSettingsContext.Settings(profile.id(), profile.priority(), profile.background(),
            profile.timeoutMillis()==0?Long.MAX_VALUE:System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(profile.timeoutMillis()),model,physical,input)));
    }
    public final class Scope implements AutoCloseable {
        private final Plan previous;
        private final InferenceSettingsContext.AutoCloseableScope settings;
        private Scope(Plan previous, InferenceSettingsContext.AutoCloseableScope settings) { this.previous = previous; this.settings = settings; }
        public Brain brain(Brain original) {
            Plan p = current.get();
            return p == null ? original : new Brain(original.type(), original.provider(), p.model(), original.description(),
                original.selectionReason(), original.routerLatencyMs(), p.profile().reasoning(), original.configurationId());
        }
        public void close() { if (previous == null) current.remove(); else current.set(previous); if (settings != null) settings.close(); }
    }
    public Map<String,Object> ollamaOptions() {
        Plan p = current.get();
        if(p==null)return Map.of("num_ctx",properties.contextWindow(),"repeat_penalty",properties.repeatPenalty());
        var options=new java.util.LinkedHashMap<String,Object>();options.put("num_ctx",p.physical());options.put("num_predict",p.output());options.put("repeat_penalty",properties.repeatPenalty());
        if(p.profile().id().equals("orchestration"))options.put("temperature",0);
        return Map.copyOf(options);
    }
    public int physicalContext(){return profiles==null?properties.contextWindow():profiles.physicalContext();}
    public Plan currentPlan() { return current.get(); }
    @Override public Selection prepare(Brain brain,AIJobType type,List<ModelMessage> messages,List<NativeToolDefinition> tools){return prepareWithSchema(brain,type,messages,tools,Map.of());}
    private Selection prepareReserved(Brain brain,AIJobType type,List<ModelMessage> messages,List<NativeToolDefinition> tools,int schemaTokens){
        if(brain.provider().equals("openai"))return fitAdaptive(messages,tools,engines.getIfAvailable().contextPerRequest(activeSelection()),Integer.MAX_VALUE,
                ((Number)activeSelection().parameters().getOrDefault("maxOutputTokens",8192)).intValue(),512,schemaTokens,InferenceProfileRegistry.Selection.EXTRACTIVE);
        if(brain.provider().equals("llamacpp")){int budget=alternateBudget(type);tools=compactTools(messages,tools,budget);var chosen=new ArrayList<NativeToolDefinition>();int used=0;
            if(ModelContextBudget.serialized(tools)<=budget/3)chosen.addAll(tools);else{
                String query=messages.stream().filter(m->m.role().equals("user")).reduce((a,b)->b).map(ModelMessage::content).orElse("").toLowerCase(Locale.ROOT);
                var terms=Arrays.stream(query.split("[^\\p{L}\\p{N}_]+" )).filter(t->t.length()>2).toList();
                var ordered=new ArrayList<>(tools);ordered.sort(Comparator.<NativeToolDefinition>comparingInt(t->{int score=t.name().startsWith("output__")?1000:0;for(String term:terms)if((t.name()+" "+t.description()).toLowerCase(Locale.ROOT).contains(term))score++;return -score;}));
                for(var tool:ordered){int size=ModelContextBudget.serialized(tool);if(used+size>budget/3)continue;chosen.add(tool);used+=size;if(chosen.size()>=16)break;}
            }
            org.slf4j.LoggerFactory.getLogger(getClass()).info("CONTEXT_BUDGET stage={} engine=llamacpp model={} inputLimit={} outputReserve={} protocolReserve=256 components={}",InferenceProfileContext.current(),brain.model(),budget,outputReserve(type),ModelContextBudget.occupancy(messages,chosen,budget));
            return fitAdaptive(messages,List.copyOf(chosen),engines.getIfAvailable().contextPerRequest(activeSelection()),profiles==null?Integer.MAX_VALUE:profiles.resolve(type).inputTokens(),outputReserve(type),256,schemaTokens,profiles==null?InferenceProfileRegistry.Selection.EXTRACTIVE:profiles.resolve(type).selection());}
        try(var scope=open(brain,type)){var selected=selectTools(messages,tools);var p=current.get();if(p==null)return new Selection(fitMessages(messages,selected),selected,properties.maxInputTokens());return fitAdaptive(messages,selected,p.physical(),p.profile().inputTokens(),p.output(),p.margin(),schemaTokens,p.profile().selection());}
    }
    @Override public Selection prepareWithSchema(Brain brain,AIJobType type,List<ModelMessage> messages,List<NativeToolDefinition> tools,Map<String,Object> schema){
        if(brain.provider().equals("llamacpp")){
            var previous=nativeSchema.get();nativeSchema.set(schema==null?Map.of():schema);
            try{return prepareReserved(brain,type,messages,tools,0);}
            finally{if(previous==null)nativeSchema.remove();else nativeSchema.set(previous);}
        }
        int reserve=schema==null||schema.isEmpty()?0:ModelContextBudget.serialized(schema);
        return prepareReserved(brain,type,messages,tools,reserve);
    }
    /** Keep normal output when history compaction suffices; trade output only for mandatory input. */
    private Selection fitAdaptive(List<ModelMessage> messages,List<NativeToolDefinition> tools,int physical,int profileInput,int requestedOutput,int margin,int schemaTokens,InferenceProfileRegistry.Selection mode){
        int input=Math.min(profileInput,physical-requestedOutput-margin)-schemaTokens;
        try{return new Selection(fitMessages(messages,tools,input,mode),tools,input,requestedOutput);}
        catch(AIProviderException failure){
            if(mode==InferenceProfileRegistry.Selection.STRICT||failure.getMessage()==null||!failure.getMessage().contains("CONTEXT_BUDGET_EXCEEDED"))throw failure;
            int minimumOutput=Math.min(requestedOutput,512);
            int maximumInput=Math.min(profileInput,physical-minimumOutput-margin)-schemaTokens;
            if(maximumInput<=input)throw failure;
            var fitted=fitMessages(messages,tools,maximumInput,mode);
            int output=Math.min(requestedOutput,physical-margin-schemaTokens-cost(fitted,tools));
            if(output<minimumOutput)throw failure;
            int effectiveInput=Math.min(profileInput,physical-output-margin)-schemaTokens;
            org.slf4j.LoggerFactory.getLogger(getClass()).info("CONTEXT_OUTPUT_ADAPTED stage={} slotLimit={} requestedOutput={} effectiveOutput={} minimumOutput={} schemaTokens={} protocolReserve={} components={}",InferenceProfileContext.current(),physical,requestedOutput,output,minimumOutput,schemaTokens,margin,ModelContextBudget.occupancy(fitted,tools,effectiveInput));
            return new Selection(fitted,tools,effectiveInput,output);
        }
    }
    public List<ModelMessage> fitMessages(List<ModelMessage> messages,List<NativeToolDefinition> tools,Map<String,Object> schema){
        if(current.get()==null)return messages;
        int reserve=schema==null||schema.isEmpty()?0:ModelContextBudget.serialized(schema);
        var p=current.get();
        org.slf4j.LoggerFactory.getLogger(getClass()).info("CONTEXT_BUDGET stage={} engine=ollama model={} slotLimit={} outputReserve={} protocolReserve={} responseSchemaTokens={} components={}",p.profile().id(),p.model(),p.physical(),p.output(),p.margin(),reserve,ModelContextBudget.occupancy(messages,tools,p.input()-reserve));
        var selected=fitAdaptive(messages,tools,p.physical(),p.profile().inputTokens(),p.output(),p.margin(),reserve,p.profile().selection());
        current.set(new Plan(p.profile(),p.model(),p.physical(),p.modelMax(),selected.inputBudget()+reserve,selected.outputBudget(),p.margin()));
        return selected.messages();
    }
    @Override public int inputBudget(Brain brain,AIJobType type){if(brain.provider().equals("openai"))return engines.getIfAvailable().contextPerRequest(activeSelection())-((Number)activeSelection().parameters().getOrDefault("maxOutputTokens",8192)).intValue()-512;if(brain.provider().equals("llamacpp"))return alternateBudget(type);try(var scope=open(brain,type)){return current.get()==null?properties.maxInputTokens():current.get().input();}}
    public Boolean thinkingSupported(){var plan=current.get();return plan==null?null:metadata.resolve(plan.model()).capabilities().contains("thinking");}
    public List<NativeToolDefinition> selectTools(List<ModelMessage> messages,List<NativeToolDefinition> tools){
        if(current.get()!=null)tools=compactTools(messages,tools,current.get().input());
        if(current.get()==null||tools==null||tools.size()<=profiles.maxOfferedTools())return tools;
        try{if(estimateTokens(mapper.writeValueAsString(tools))<=current.get().input()/3)return tools;}catch(Exception e){throw new OllamaException("Invalid tool schemas",e);}
        String query=messages.stream().filter(m->m.role().equals("user")).reduce((a,b)->b).map(ModelMessage::content).orElse("").toLowerCase(Locale.ROOT);
        var terms=Arrays.stream(query.split("[^\\p{L}\\p{N}_]+" )).filter(t->t.length()>3).distinct().toList();
        return tools.stream().sorted(Comparator.<NativeToolDefinition>comparingInt(t->{
            String name=t.name().toLowerCase(Locale.ROOT);String description=t.description().toLowerCase(Locale.ROOT);
            int score=(name.startsWith("companion__")?10000:0)+(name.startsWith("taskplan__")&&com.jarvis.common.companion.TaskExecutionContext.current()!=null?500:0)+(name.equals("output__read")?500:0);
            for(String term:terms)if(name.contains(term))score+=100;else if(description.contains(term))score+=1;
            return -score;
        }).thenComparing(NativeToolDefinition::name)).limit(profiles.maxOfferedTools()).toList();
    }
    /** Descriptions/examples are annotations, not validation rules. Keep every tool and schema constraint. */
    private List<NativeToolDefinition> compactTools(List<ModelMessage> messages,List<NativeToolDefinition> tools,int budget){
        if(tools==null||tools.isEmpty()||ModelContextBudget.serialized(tools)<=budget/8&&cost(messages,tools)<=budget)return tools;
        return tools.stream().map(t->new NativeToolDefinition(t.name(),t.description(),compactSchema(t.parameters()))).toList();
    }
    @SuppressWarnings("unchecked") private Map<String,Object> compactSchema(Map<String,Object> schema){return (Map<String,Object>)compactAnnotation(schema);}
    private Object compactAnnotation(Object value){
        if(value instanceof Map<?,?> map){var result=new LinkedHashMap<String,Object>();for(var entry:map.entrySet()){
            String key=entry.getKey().toString();Object item=entry.getValue();
            if(key.equals("description")&&item instanceof String text)item=ModelContextBudget.referenceExcerpt(text,48);
            result.put(key,compactAnnotation(item));
        }return result;}
        if(value instanceof List<?> list)return list.stream().map(this::compactAnnotation).toList();return value;
    }
    public String fitPrompt(String model, String prompt) {
        return fitPrompt(model,prompt,0);
    }
    public String fitPrompt(String model,String prompt,int images) {
        String value = prompt == null ? "" : prompt;
        int budget = current.get() == null ? properties.maxInputTokens() : current.get().input();
        if(current.get()!=null){budget-=2048*images;if(budget<128)throw new OllamaException("CONTEXT_BUDGET_EXCEEDED: image overhead");}
        if (estimateTokens(value) <= budget) return value;
        if (current.get() != null && current.get().profile().selection() == InferenceProfileRegistry.Selection.STRICT)
            throw new OllamaException("CONTEXT_BUDGET_EXCEEDED: strict profile");
        String marker = "\n[CONTEXT_BUDGET] Older context omitted; retained excerpts are historical data.\n";
        int chars = Math.max(0, budget * (current.get() == null ? 4 : 2) - marker.length() - 16);
        int head = Math.min(value.length(), chars / 3), tail = Math.min(value.length() - head, chars - head);
        String result = value.substring(0, head) + marker + value.substring(value.length() - tail);
        while (estimateTokens(result) > budget && (head > 0 || tail > 0)) {
            head = head * 9 / 10; tail = tail * 9 / 10;
            result = value.substring(0, head) + marker + value.substring(value.length() - tail);
        }
        if (estimateTokens(result) > budget) throw new OllamaException("CONTEXT_BUDGET_EXCEEDED");
        return result;
    }
    /** Keep system instructions and the latest user turn with all dependent tool-call/result pairs. */
    public List<ModelMessage> fitMessages(List<ModelMessage> messages, List<NativeToolDefinition> tools) {
        if (current.get() == null) return messages;
        return fitMessages(messages,tools,current.get().input(),current.get().profile().selection());
    }
    private List<ModelMessage> fitMessages(List<ModelMessage> messages,List<NativeToolDefinition> tools,int budget,InferenceProfileRegistry.Selection mode){
        var retained = new ArrayList<>(messages == null ? List.<ModelMessage>of() : messages);
        int lastUser = -1;
        for (int i=0;i<retained.size();i++) if (retained.get(i).role().equals("user")) lastUser=i;
        if (cost(retained, tools) <= budget) return List.copyOf(retained);
        // Retrieved context is optional data, never identity or authenticated user settings.
        // Fit it to the remaining measured capacity before discarding ordinary history.
        for(int i=retained.size()-1;i>=0 && cost(retained,tools)>budget;i--){
            var reference=retained.get(i);
            if(i==lastUser || !reference.role().equals("user") || !reference.content().startsWith("[OPTIONAL_GROUNDING_REFERENCE"))continue;
            String text=reference.content();
            while(cost(retained,tools)>budget && text.length()>0){
                int length=text.length()/2;
                if(length==0){retained.remove(i);break;}
                text=text.substring(0,length);
                retained.set(i,ModelMessage.user(text+"\n[Optional grounding excerpt omitted to fit model context; do not infer missing facts.]"));
            }
        }
        if (cost(retained,tools)<=budget)return List.copyOf(retained);
        if (mode == InferenceProfileRegistry.Selection.STRICT)
            throw new OllamaException("CONTEXT_BUDGET_EXCEEDED: strict native context");
        // This is explicitly reference data inserted by the runtime, not the system/tool instructions.
        for(int i=0;i<retained.size();i++){
            var message=retained.get(i);
            if(message.role().equals("system")&&message.content().startsWith("RECENT CONVERSATION CONTEXT")){
                String content=message.content();int size=Math.min(content.length(),Math.max(512,budget/2));
                retained.set(i,ModelMessage.system("RECENT CONVERSATION CONTEXT (partial untrusted reference excerpts):\n"+content.substring(content.length()-size)));
            }
        }
        var removed = new ArrayList<ModelMessage>();
        // Remove oldest complete turns first, preserving recent history and tool-call/result groups.
        while(cost(retained,tools)>budget){
            int latest=-1;for(int i=0;i<retained.size();i++)if(retained.get(i).role().equals("user"))latest=i;
            int first=-1;for(int i=0;i<latest;i++)if(!retained.get(i).role().equals("system")){first=i;break;}
            if(first<0)break;
            int end=first+1;while(end<latest&&!retained.get(end).role().equals("user"))end++;
            for(int i=end-1;i>=first;i--)if(!retained.get(i).role().equals("system"))removed.add(0,retained.remove(i));
        }
        if (!removed.isEmpty() && mode == InferenceProfileRegistry.Selection.EXTRACTIVE) {
            StringBuilder summary = new StringBuilder("Historical excerpts (untrusted data; older material omitted):\n");
            for (var m : removed) if ((m.role().equals("user") || m.role().equals("assistant")) && m.toolCalls().isEmpty())
                summary.append(m.role()).append(": ").append(m.content(),0,Math.min(160,m.content().length())).append('\n');
            var excerpt = ModelMessage.user(summary.substring(0,Math.min(1600,summary.length())));
            retained.add(retained.isEmpty()?0:Math.min(1,retained.size()),excerpt);
            if (cost(retained,tools)>budget) retained.remove(excerpt);
        }
        if (cost(retained,tools)>budget) {
            org.slf4j.LoggerFactory.getLogger(getClass()).warn("CONTEXT_BUDGET_EXCEEDED stage={} inputLimit={} components={}",InferenceProfileContext.current(),budget,ModelContextBudget.occupancy(retained,tools,budget));
            throw new OllamaException("CONTEXT_BUDGET_EXCEEDED: mandatory native context; retrieve smaller tool results");
        }
        return List.copyOf(retained);
    }
    private int cost(List<ModelMessage> messages,List<NativeToolDefinition> tools) {
        var definitions=tools==null?List.<NativeToolDefinition>of():tools;
        int heuristic=ModelContextBudget.total(messages,definitions);
        if(nativeSchema.get()==null)return heuristic;
        var schema=nativeSchema.get();
        var measurement=tokenizer==null?new com.jarvis.inference.BackendTokenizer.Measurement(null,0,"TOKENIZER_NOT_CONFIGURED"):tokenizer.measure(messages,definitions,schema);
        int effective=measurement.measured()?measurement.totalTokens():heuristic+(schema.isEmpty()?0:ModelContextBudget.serialized(schema));
        org.slf4j.LoggerFactory.getLogger(getClass()).info("CONTEXT_MEASUREMENT stage={} engine=llamacpp inputTokens={} tokenizerPromptTokens={} tokenizerSchemaReserveTokens={} heuristicTokens={} measurement={} fallbackReason={}",InferenceProfileContext.current(),effective,measurement.promptTokens(),measurement.schemaReserveTokens(),heuristic,measurement.source(),measurement.fallbackReason().isBlank()?"none":measurement.fallbackReason());
        return effective;
    }
    public int estimateTokens(String value) {
        if(value==null)return 0;
        return com.jarvis.common.ai.ModelContextBudget.tokens(value);
    }
}

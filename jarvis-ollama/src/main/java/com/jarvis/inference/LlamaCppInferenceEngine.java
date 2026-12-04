package com.jarvis.inference;
import com.fasterxml.jackson.databind.*;
import com.jarvis.common.ai.*;
import com.jarvis.common.dto.ChatResponse;
import com.jarvis.common.event.*;
import com.jarvis.ollama.InferenceDeadline;
import org.springframework.stereotype.Service;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
/** OpenAI-compatible llama-server transport behind existing Core AIProvider. */
@Service
public class LlamaCppInferenceEngine implements AIProvider {
 @org.springframework.beans.factory.annotation.Autowired(required=false) private BackendTokenizer tokenizer;
 private final ObjectMapper mapper;private final InferenceProperties properties;
 private final InferenceEngineManager manager;private final EngineAccessGate gate;
 private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
 @org.springframework.beans.factory.annotation.Autowired(required=false) private CognitiveEventBus events;
 private com.jarvis.common.ai.InferenceContextPolicy budgets;
 @org.springframework.beans.factory.annotation.Autowired public void budgets(com.jarvis.common.ai.InferenceContextPolicy value){budgets=value;}
 private com.jarvis.common.ai.ModelGateway gateway;
 @org.springframework.beans.factory.annotation.Autowired public void gateway(com.jarvis.common.ai.ModelGateway value){gateway=value;}
 @org.springframework.beans.factory.annotation.Value("${jarvis.inference.engines.error-capture-directory:${JARVIS_LLAMA_ERROR_CAPTURE_DIR:}}") private String errorCaptureDirectory="";
 private final Semaphore fallbackSlots=new Semaphore(1,true);
 public LlamaCppInferenceEngine(ObjectMapper mapper,InferenceProperties properties,InferenceEngineManager manager,EngineAccessGate gate){this.mapper=mapper;this.properties=properties;this.manager=manager;this.gate=gate;}
 public String provider(){return "llamacpp";}
 public boolean supportsStreamingChat(){return true;}
 public ChatResponse chat(Brain brain,String prompt){return chat(brain,prompt,AIJobType.CHAT);}
 public ChatResponse chat(Brain brain,String prompt,AIJobType job){return new ChatResponse(toolChat(brain,List.of(ModelMessage.user(prompt)),List.of(),job).content());}
 public void stream(String conversation,Brain brain,String prompt,AIJobType job,ChatEventSink sink){stream(conversation,brain,prompt,job,List.of(),sink);}
 public void stream(String conversation,Brain brain,String prompt,ChatEventSink sink){stream(conversation,brain,prompt,AIJobType.CHAT,List.of(),sink);}
 public void stream(String conversation,Brain brain,String prompt,AIJobType job,List<ImageAttachment> images,ChatEventSink sink){
  long start=System.nanoTime();var result=streamChat(brain,List.of(ModelMessage.user(prompt,images)),List.of(),Map.of(),job,e->{
   if(e.type()==ModelStreamEvent.Type.CONTENT)sink.publish(TokenEvent.create(conversation,e.text()));
   if(e.type()==ModelStreamEvent.Type.REASONING)sink.publish(ThinkingTokenEvent.create(conversation,e.text()));
  });long ms=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);
  sink.publish(GenerationFinishedEvent.create(conversation,ms,brain.type(),brain.model(),result.usage().promptTokens(),result.usage().completionTokens(),null));
 }
 public ModelResponse toolChat(Brain brain,List<ModelMessage> messages,List<NativeToolDefinition> tools,AIJobType job){return streamChat(brain,messages,tools,Map.of(),job,e->{});}
 public ModelResponse streamChat(Brain brain,List<ModelMessage> messages,List<NativeToolDefinition> tools,Map<String,Object> schema,AIJobType job,Consumer<ModelStreamEvent> sink){
  var diagnostics=com.jarvis.common.diagnostics.InferenceDiagnosticsContext.current();
  String requestId=diagnostics!=null&&diagnostics.getRequestId()!=null?diagnostics.getRequestId().toString():"inference-"+UUID.randomUUID();
  try(var residency=gate.enter(provider())){
   var selected=manager.selection();if(!selected.model().equals(brain.model())||!brain.configurationId().isEmpty()&&!selected.configurationId().equals(brain.configurationId()))throw new AIProviderException("STALE_CONFIGURATION: model changed; task was not reassigned");
   manager.validateCapabilities(messages,tools,schema);
   int preparedOutput=0;
   if(budgets!=null){var prepared=budgets.prepareWithSchema(brain,job,messages,tools,schema);messages=prepared.messages();tools=prepared.tools();preparedOutput=prepared.outputBudget();}
   messages=SystemMessageCompatibility.normalize(messages,rendersLaterSystemMessages(selected));
   if(gateway==null&&!fallbackSlots.tryAcquire(30,TimeUnit.SECONDS))throw new AIProviderException("ENGINE_BUSY");
   try(var admission=gateway==null?null:gateway.acquire(job,"llamacpp");var deadline=new InferenceDeadline()){
    var p=selected.parameters();Map<String,Object> body=new LinkedHashMap<>();body.put("model",brain.model());body.put("stream",true);body.put("stream_options",Map.of("include_usage",true));
    body.put("messages",messages.stream().map(this::message).toList());
    if(!tools.isEmpty())body.put("tools",tools.stream().map(t->Map.of("type","function","function",Map.of("name",t.name(),"description",t.description(),"parameters",t.parameters()))).toList());
    if(!schema.isEmpty())body.put("response_format",Map.of("type","json_schema","json_schema",Map.of("name","response","strict",true,"schema",schema)));
    Map<String,String> mapping=Map.of("maxOutputTokens","max_tokens","temperature","temperature","topP","top_p","topK","top_k","repeatPenalty","repeat_penalty","seed","seed","reasoningEffort","reasoning_effort");
    mapping.forEach((k,v)->{if(p.containsKey(k))body.put(v,p.get(k));});
    int outputReserve=preparedOutput>0?preparedOutput:budgets instanceof com.jarvis.ollama.ContextBudgetService policy?policy.outputReserve(job):((Number)p.getOrDefault("maxOutputTokens",1024)).intValue();
    body.put("max_tokens",outputReserve);
    int perSlot=manager.contextPerRequest(selected);if(perSlot<1)perSlot=((Number)p.getOrDefault("contextSize",4096)).intValue()/((Number)p.getOrDefault("parallelSlots",1)).intValue();

    // Count text and schemas separately from base64 image transport. Reserve output includes reasoning tokens.
    long promptBytes=0;for(var m:messages)promptBytes+=m.content().getBytes(java.nio.charset.StandardCharsets.UTF_8).length+mapper.writeValueAsBytes(m.toolCalls()).length+128;
    promptBytes+=mapper.writeValueAsBytes(tools).length+mapper.writeValueAsBytes(schema).length;
    long estimated=com.jarvis.common.ai.ModelContextBudget.total(messages,tools)+(schema.isEmpty()?0:com.jarvis.common.ai.ModelContextBudget.serialized(schema))+256;
    org.slf4j.LoggerFactory.getLogger(getClass()).info("CONTEXT_REQUEST stage={} engine=llamacpp model={} slotLimit={} outputReserve={} protocolReserve=256 responseSchemaTokens={} estimatedTokens={} promptBytes={} components={}",InferenceProfileContext.current(),brain.model(),perSlot,outputReserve,ModelContextBudget.serialized(schema),estimated,promptBytes,ModelContextBudget.occupancy(messages,tools,perSlot-outputReserve-256));
    var measurement=tokenizer==null?new BackendTokenizer.Measurement(null,0,"TOKENIZER_NOT_CONFIGURED"):tokenizer.measure(body);
    if(measurement.measured())estimated=(long)measurement.totalTokens()+256;
    org.slf4j.LoggerFactory.getLogger(getClass()).info("CONTEXT_REQUEST_MEASURED stage={} engine=llamacpp model={} inputTokens={} tokenizerPromptTokens={} tokenizerSchemaReserveTokens={} outputReserve={} slotLimit={} measurement={} fallbackReason={}",InferenceProfileContext.current(),brain.model(),estimated-256,measurement.promptTokens(),measurement.schemaReserveTokens(),outputReserve,perSlot,measurement.source(),measurement.fallbackReason().isBlank()?"none":measurement.fallbackReason());
    if(estimated+outputReserve>perSlot)throw new AIProviderException("CONTEXT_BUDGET_EXCEEDED: mandatory request exceeds per-slot context");
    Duration timeout=Duration.ofSeconds(((Number)p.getOrDefault("timeoutSeconds",120)).longValue());
    if(events!=null)events.publish(CognitiveEventType.EXECUTION_TRACE,"CONTEXT_OCCUPANCY","Model context budget",null,com.jarvis.common.ai.ModelContextBudget.occupancy(messages,tools,perSlot-outputReserve-256));
    var request=HttpRequest.newBuilder(URI.create(properties.baseUrl()+"/v1/chat/completions")).timeout(timeout).header("Content-Type","application/json").header("X-Request-ID",requestId).POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body))).build();
    long started=System.nanoTime();long[] first={0},reasoningChunks={0};
    var response=http.send(request,HttpResponse.BodyHandlers.ofInputStream());
    try(var rawInput=response.body()){
     InferenceDeadline.attach(rawInput);
     // HttpRequest bounds header wait; only a stalled read should terminate a progressing SSE body.
     var input=new LlamaIdleInputStream(rawInput,timeout);
     var privateText=new ArrayList<String>();for(var m:messages){privateText.add(m.content());for(var call:m.toolCalls())privateText.add(mapper.writeValueAsString(call.arguments()));}
     if(response.statusCode()!=200){
      byte[] raw=input.readNBytes(8192);JsonNode parsed=null;try{parsed=mapper.readTree(raw);}catch(IOException unstructured){/* typed as generic backend error below */}
      var failure=LlamaBackendError.http(response.statusCode(),parsed,privateText);
      org.slf4j.LoggerFactory.getLogger(getClass()).warn("LLAMA_HTTP_ERROR requestId={} stage={} engine=llamacpp model={} code=BACKEND_HTTP_{} details={}",requestId,InferenceProfileContext.current(),brain.model(),response.statusCode(),failure.details());
      var correlation=Map.<String,Object>of("requestId",requestId,"engine",provider(),"model",brain.model(),"profile",Objects.toString(InferenceProfileContext.current(),"default"),"configurationId",selected.configurationId());
      LlamaErrorCapture.save(errorCaptureDirectory,mapper,body,correlation,failure.details()).ifPresent(path->org.slf4j.LoggerFactory.getLogger(getClass()).warn("LLAMA_ERROR_CAPTURE requestId={} file={} privacy=OWNER_ONLY_REQUEST_REPLAY",requestId,path));
      throw failure;
     }
     ModelResponse result;
     try{result=new OpenAiStreamDecoder(mapper,privateText).decode(new BufferedReader(new InputStreamReader(input,java.nio.charset.StandardCharsets.UTF_8)),e->{if(e.type()==ModelStreamEvent.Type.FIRST_TOKEN){first[0]=System.nanoTime();if(events!=null)events.publish(CognitiveEventType.FIRST_TOKEN_RECEIVED,"RECEIVED","First model output received",null,Map.of("latencyMs",TimeUnit.NANOSECONDS.toMillis(first[0]-started),"provider",provider()));}if(e.type()==ModelStreamEvent.Type.REASONING){if(reasoningChunks[0]++==0&&events!=null)events.publish(CognitiveEventType.THINKING_STARTED,"STARTED","Provider reasoning started",null,Map.of("channel","REASONING","provider",provider()));}if(e.type()==ModelStreamEvent.Type.REASONING&&events!=null)events.publish(CognitiveEventType.THINKING_TOKEN,"THINKING",e.text(),null,Map.of("text",e.text(),"index",reasoningChunks[0],"channel","REASONING","provider",provider()));sink.accept(e);});}
     catch(LlamaBackendError failure){
      org.slf4j.LoggerFactory.getLogger(getClass()).error("LLAMA_SSE_ERROR requestId={} engine=llamacpp model={} profile={} configurationId={} elapsedMs={} reasoningChunks={} details={}",requestId,brain.model(),InferenceProfileContext.current(),selected.configurationId(),TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started),reasoningChunks[0],failure.details());
      var correlation=Map.<String,Object>of("requestId",requestId,"engine",provider(),"model",brain.model(),"profile",Objects.toString(InferenceProfileContext.current(),"default"),"configurationId",selected.configurationId());
      LlamaErrorCapture.save(errorCaptureDirectory,mapper,body,correlation,failure.details()).ifPresent(path->org.slf4j.LoggerFactory.getLogger(getClass()).warn("LLAMA_ERROR_CAPTURE requestId={} file={} privacy=OWNER_ONLY_REQUEST_REPLAY",requestId,path));
      throw failure;
     }
     if(reasoningChunks[0]>0&&events!=null)events.publish(CognitiveEventType.THINKING_FINISHED,"FINISHED","Provider reasoning finished",null,Map.of("channel","REASONING","chunks",reasoningChunks[0],"provider",provider()));
     manager.metrics(started,first[0],result.usage());
     if(events!=null){var usage=new LinkedHashMap<String,Object>();usage.put("provider",provider());usage.put("model",brain.model());usage.put("measured",result.usage().promptTokens()>0);if(result.usage().promptTokens()>0){usage.put("inputTokens",result.usage().promptTokens());usage.put("outputTokens",result.usage().completionTokens());}events.publish(CognitiveEventType.TOKEN_USAGE,"MEASURED","Model token usage",null,usage);}
     return result;
    }
   }finally{if(gateway==null)fallbackSlots.release();}
  }catch(InterruptedException e){Thread.currentThread().interrupt();throw new AIProviderException("CANCELLED",e);}
   catch(LlamaIdleInputStream.IdleTimeoutException e){
    if(Thread.currentThread().isInterrupted())throw new AIProviderException("CANCELLED",e);
    throw new AIProviderException("INFERENCE_STREAM_IDLE_TIMEOUT: no response data from llama-server",e);
   }
   catch(IOException e){throw new AIProviderException("INFERENCE_TRANSPORT_FAILED",e);}
 }
 private final Map<String,Boolean> templateSystemSupport=new ConcurrentHashMap<>();
 /** Probed once per active configuration; unknown is treated as "dropped" (normalization is lossless). */
 boolean rendersLaterSystemMessages(InferenceControl.Selection selected){
  String key=selected.configurationId()+"/"+selected.model();
  var known=templateSystemSupport.get(key);if(known!=null)return known;
  var probe=tokenizer==null?Optional.<Boolean>empty():tokenizer.rendersLaterSystemMessages();
  org.slf4j.LoggerFactory.getLogger(getClass()).info("LLAMA_TEMPLATE_PROBE configurationId={} model={} laterSystemMessages={} adaptation={}",selected.configurationId(),selected.model(),probe.map(v->v?"RENDERED":"DROPPED").orElse("UNKNOWN"),probe.orElse(false)?"NONE":"MERGE_LEADING_AND_ATTRIBUTE_LATER");
  probe.ifPresent(value->templateSystemSupport.put(key,value)); // unknown is re-probed later
  return probe.orElse(false);
 }
 static String safeBackendError(InputStream input)throws IOException{
  byte[] bytes=input.readNBytes(8192);
  try{var error=new ObjectMapper().readTree(bytes).path("error");var safe=new LinkedHashMap<String,Object>();
   for(String key:List.of("code","type","n_ctx","n_prompt_tokens","n_predict")){var value=error.path(key);if(value.isNumber())safe.put(key,value.numberValue());else if(value.isTextual()&&value.asText().matches("[A-Za-z0-9_.-]{1,80}"))safe.put(key,value.asText());}
   String message=error.path("message").asText("").toLowerCase(Locale.ROOT);
   if(message.contains("context")||message.contains("n_ctx"))safe.put("category","CONTEXT_LIMIT");else if(message.contains("slot"))safe.put("category","SLOT_UNAVAILABLE");else if(message.contains("schema"))safe.put("category","INVALID_SCHEMA");
   return safe.isEmpty()?"backend rejected request (body withheld)":safe.toString();
  }catch(Exception ignored){return "backend rejected request (unstructured body withheld)";}
 }
 private Map<String,Object> message(ModelMessage m){
  Map<String,Object> row=new LinkedHashMap<>();row.put("role",m.role());row.put("content",m.content());
  if(!m.images().isEmpty()){
   var parts=new ArrayList<Map<String,Object>>();
   for(var image:m.images()){byte[] bytes;try{bytes=Base64.getDecoder().decode(image.base64Data());}catch(IllegalArgumentException e){throw new AIProviderException("INVALID_IMAGE");}
    String mime=bytes.length>3&&(bytes[0]&255)==0xff&&(bytes[1]&255)==0xd8?"image/jpeg":bytes.length>8&&(bytes[0]&255)==137&&bytes[1]==80&&bytes[2]==78&&bytes[3]==71?"image/png":null;
    if(mime==null)throw new AIProviderException("UNSUPPORTED_IMAGE_FORMAT: PNG/JPEG required");
    parts.add(Map.of("type","image_url","image_url",Map.of("url","data:"+mime+";base64,"+image.base64Data())));
   }
   // The GPT-OSS Vision template expects image parts before the question.
   parts.add(Map.of("type","text","text",m.content()));row.put("content",parts);
  }
  if(!m.toolCallId().isEmpty())row.put("tool_call_id",m.toolCallId());
  if(!m.toolCalls().isEmpty())row.put("tool_calls",m.toolCalls().stream().map(t->{try{return Map.of("id",t.id(),"type","function","function",Map.of("name",t.name(),"arguments",mapper.writeValueAsString(t.arguments())));}catch(Exception e){throw new AIProviderException("INVALID_TOOL_ARGUMENTS",e);}}).toList());
  return row;
 }
}

package com.jarvis.inference;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.common.ai.*;
import com.jarvis.common.dto.ChatResponse;
import com.jarvis.common.event.*;
import com.jarvis.ollama.InferenceDeadline;
import org.springframework.stereotype.Service;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** OpenAI Chat Completions transport; native tool calls stay in the existing Core tool loop. */
@Service
public class OpenAiInferenceEngine implements AIProvider {
    private final ObjectMapper mapper;
    private final InferenceEngineManager manager;
    private final EngineAccessGate gate;
    private final HttpClient http;
    private final URI endpoint;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private ModelGateway gateway;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private InferenceContextPolicy budgets;
    @org.springframework.beans.factory.annotation.Autowired
    public OpenAiInferenceEngine(ObjectMapper mapper,InferenceEngineManager manager,EngineAccessGate gate) {
        this(mapper,manager,gate,HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build(),URI.create("https://api.openai.com/v1/chat/completions"));
    }
    OpenAiInferenceEngine(ObjectMapper mapper,InferenceEngineManager manager,EngineAccessGate gate,HttpClient http,URI endpoint) {
        this.mapper=mapper;this.manager=manager;this.gate=gate;this.http=http;this.endpoint=endpoint;
    }
    public String provider(){return "openai";}
    public boolean supportsStreamingChat(){return true;}
    public ChatResponse chat(Brain brain,String prompt){return new ChatResponse(toolChat(brain,List.of(ModelMessage.user(prompt)),List.of(),AIJobType.CHAT).content());}
    public void stream(String conversation,Brain brain,String prompt,ChatEventSink sink){stream(conversation,brain,prompt,AIJobType.CHAT,List.of(),sink);}
    public void stream(String conversation,Brain brain,String prompt,AIJobType job,List<ImageAttachment> images,ChatEventSink sink){
        long start=System.nanoTime();
        var result=streamChat(brain,List.of(ModelMessage.user(prompt,images)),List.of(),Map.of(),job,event->{
            if(event.type()==ModelStreamEvent.Type.CONTENT)sink.publish(TokenEvent.create(conversation,event.text()));
        });
        sink.publish(GenerationFinishedEvent.create(conversation,TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start),brain.type(),brain.model(),result.usage().promptTokens(),result.usage().completionTokens(),null));
    }
    public ModelResponse toolChat(Brain brain,List<ModelMessage> messages,List<NativeToolDefinition> tools,AIJobType job){
        return streamChat(brain,messages,tools,Map.of(),job,event->{});
    }
    public ModelResponse streamChat(Brain brain,List<ModelMessage> messages,List<NativeToolDefinition> tools,Map<String,Object> schema,AIJobType job,Consumer<ModelStreamEvent> sink){
        try(var lease=gate.enter(provider());var admission=gateway==null?null:gateway.acquire(job,provider());var deadline=new InferenceDeadline()){
            var selection=manager.selection();
            if(!selection.model().equals(brain.model())||!brain.configurationId().isBlank()&&!selection.configurationId().equals(brain.configurationId()))throw new AIProviderException("STALE_CONFIGURATION");
            int output=((Number)selection.parameters().getOrDefault("maxOutputTokens",8192)).intValue();
            if(budgets!=null){var prepared=budgets.prepareWithSchema(brain,job,messages,tools,schema);messages=prepared.messages();tools=prepared.tools();if(prepared.outputBudget()>0)output=prepared.outputBudget();}
            Map<String,Object> body=new LinkedHashMap<>();body.put("model",brain.model());body.put("messages",messages.stream().map(this::message).toList());
            body.put("stream",true);body.put("stream_options",Map.of("include_usage",true));body.put("max_completion_tokens",output);body.put("store",false);
            if(!tools.isEmpty())body.put("tools",tools.stream().map(tool->Map.of("type","function","function",Map.of("name",tool.name(),"description",tool.description(),"parameters",tool.parameters()))).toList());
            if(!schema.isEmpty())body.put("response_format",Map.of("type","json_schema","json_schema",Map.of("name","response","strict",false,"schema",schema)));
            var request=HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(180)).header("Content-Type","application/json")
                    .header("Authorization","Bearer "+manager.openAiKey()).POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body))).build();
            long started=System.nanoTime();long[] first={0};
            var response=http.send(request,HttpResponse.BodyHandlers.ofInputStream());
            try(var input=response.body();var timer=Executors.newSingleThreadScheduledExecutor()){
                InferenceDeadline.attach(input);
                var alarm=timer.schedule(()->{try{input.close();}catch(IOException ignored){}},180,TimeUnit.SECONDS);
                try{
                    if(response.statusCode()!=200)throw new AIProviderException("OPENAI_HTTP_"+response.statusCode()+": "+httpError(response.statusCode()));
                    var result=new OpenAiStreamDecoder(mapper).decode(new BufferedReader(new InputStreamReader(input,StandardCharsets.UTF_8)),event->{if(event.type()==ModelStreamEvent.Type.FIRST_TOKEN)first[0]=System.nanoTime();sink.accept(event);});
                    manager.metrics(started,first[0],result.usage());return result;
                }finally{alarm.cancel(false);timer.shutdownNow();}
            }
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new AIProviderException("CANCELLED");}
        catch(IOException e){throw new AIProviderException("OPENAI_TRANSPORT_FAILED");}
    }
    static String httpError(int status){return switch(status){case 401->"Nieprawidłowy klucz OpenAI API";case 403->"Brak dostępu do modelu OpenAI";case 404->"Model nie jest dostępny dla tego konta lub endpointu";case 429->"Limit zapytań lub środków OpenAI API";default->"Żądanie do OpenAI nie powiodło się";};}
    private Map<String,Object> message(ModelMessage message){
        Map<String,Object> row=new LinkedHashMap<>();row.put("role",message.role());row.put("content",message.content());
        if(!message.images().isEmpty()){
            var parts=new ArrayList<Map<String,Object>>();parts.add(Map.of("type","text","text",message.content()));
            for(var image:message.images())parts.add(Map.of("type","image_url","image_url",Map.of("url","data:image/"+(image.base64Data().startsWith("/9j/")?"jpeg":"png")+";base64,"+image.base64Data())));
            row.put("content",parts);
        }
        if(!message.toolCallId().isEmpty())row.put("tool_call_id",message.toolCallId());
        if(!message.toolCalls().isEmpty())row.put("tool_calls",message.toolCalls().stream().map(call->{try{return Map.of("id",call.id(),"type","function","function",Map.of("name",call.name(),"arguments",mapper.writeValueAsString(call.arguments())));}catch(Exception e){throw new AIProviderException("INVALID_TOOL_ARGUMENTS");}}).toList());
        return row;
    }
}

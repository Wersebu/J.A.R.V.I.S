package com.jarvis.inference;

import com.fasterxml.jackson.databind.*;
import org.springframework.stereotype.Service;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;

/** Uses the resident llama.cpp template and tokenizer; never loads a model for counting. */
@Service
public class BackendTokenizer {
    private final ObjectMapper mapper;
    private final String baseUrl;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    public BackendTokenizer(ObjectMapper mapper, InferenceProperties properties) { this.mapper=mapper; baseUrl=properties.baseUrl(); }
    public record Measurement(Integer promptTokens,int schemaReserveTokens,String fallbackReason) {
        public boolean measured(){return promptTokens!=null;}
        public int totalTokens(){return Math.addExact(promptTokens,schemaReserveTokens);}
        public String source(){return measured()?"BACKEND_TOKENIZER":"UTF8_HEURISTIC_NOT_TOKENIZER";}
    }
    public OptionalInt count(Map<String,Object> chat) {
        var measurement=measure(chat);return measurement.measured()?OptionalInt.of(measurement.totalTokens()):OptionalInt.empty();
    }
    public Measurement measure(List<com.jarvis.common.ai.ModelMessage> messages,List<com.jarvis.common.ai.NativeToolDefinition> tools,Map<String,Object> schema) {
        if(messages.stream().anyMatch(m->!m.images().isEmpty()))return new Measurement(null,0,"MULTIMODAL_INPUT");
        var chat=new LinkedHashMap<String,Object>();
        chat.put("messages",messages.stream().map(m->{
            var row=new LinkedHashMap<String,Object>();row.put("role",m.role());row.put("content",m.content());
            if(!m.toolCallId().isBlank())row.put("tool_call_id",m.toolCallId());
            if(!m.toolCalls().isEmpty())row.put("tool_calls",m.toolCalls().stream().map(t->{try{return Map.of("id",t.id(),"type","function","function",Map.of("name",t.name(),"arguments",mapper.writeValueAsString(t.arguments())));}catch(Exception e){throw new IllegalArgumentException("Invalid tool arguments",e);}}).toList());
            return row;
        }).toList());
        if(!tools.isEmpty())chat.put("tools",tools.stream().map(t->Map.of("type","function","function",Map.of("name",t.name(),"description",t.description(),"parameters",t.parameters()))).toList());
        if(!schema.isEmpty())chat.put("response_format",Map.of("type","json_schema","json_schema",Map.of("name","response","strict",true,"schema",schema)));
        return measure(chat);
    }
    /**
     * Real capability probe of the resident chat template: does it render a {@code system} message that
     * follows a user turn? Empty when the server cannot answer (endpoint missing, template rejects the
     * shape), which callers must treat as "not rendered".
     */
    public Optional<Boolean> rendersLaterSystemMessages() {
        try {
            var probe=List.of(Map.of("role","system","content","JARVIS_PROBE_LEADING"),Map.of("role","user","content","JARVIS_PROBE_USER"),Map.of("role","system","content","JARVIS_PROBE_LATER"));
            String prompt=post("/apply-template",Map.of("messages",probe)).path("prompt").textValue();
            if(prompt==null||!prompt.contains("JARVIS_PROBE_USER"))return Optional.empty();
            return Optional.of(prompt.contains("JARVIS_PROBE_LATER"));
        } catch(InterruptedException e) { Thread.currentThread().interrupt(); return Optional.empty(); }
        catch(Exception e) { return Optional.empty(); }
    }
    public Measurement measure(Map<String,Object> chat) {
        // Template-only counting cannot measure multimodal embeddings.
        if (mapper.valueToTree(chat.get("messages")).toString().contains("image_url")) return new Measurement(null,0,"MULTIMODAL_INPUT");
        try {
            var input=new LinkedHashMap<String,Object>();
            input.put("messages",chat.get("messages"));
            if(chat.containsKey("tools"))input.put("tools",chat.get("tools"));
            String prompt=post("/apply-template",input).path("prompt").textValue();
            if(prompt==null)return new Measurement(null,0,"TEMPLATE_PROMPT_MISSING");
            int count=tokens(prompt),reserve=0;
            // Older apply-template endpoints may ignore tools/response_format. Reserve their
            // serialized tokens separately, even when a newer template already includes them.
            for(String key:List.of("tools","response_format"))if(chat.containsKey(key))reserve=Math.addExact(reserve,tokens(mapper.writeValueAsString(chat.get(key))));
            return new Measurement(count,reserve,"");
        } catch(InterruptedException e) { Thread.currentThread().interrupt(); throw new com.jarvis.common.ai.AIProviderException("Token counting cancelled",e); }
        catch(Exception e) { return new Measurement(null,0,e instanceof java.io.IOException && e.getMessage()!=null && e.getMessage().startsWith("TOKENIZER_")?e.getMessage():e.getClass().getSimpleName()); }
    }
    private int tokens(String content) throws Exception {
        var tokens=post("/tokenize",Map.of("content",content,"add_special",false,"parse_special",true)).path("tokens");
        if(!tokens.isArray())throw new java.io.IOException("Invalid tokenizer response");
        return tokens.size();
    }
    private JsonNode post(String path,Object data) throws Exception {
        var request=HttpRequest.newBuilder(URI.create(baseUrl+path)).timeout(Duration.ofSeconds(3))
            .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(data))).build();
        var response=http.send(request,HttpResponse.BodyHandlers.ofInputStream());
        try(var body=response.body()) {
            if(response.statusCode()!=200)throw new java.io.IOException("TOKENIZER_HTTP_"+response.statusCode());
            return mapper.readTree(body);
        }
    }
}

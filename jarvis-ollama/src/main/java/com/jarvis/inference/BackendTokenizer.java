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
    public OptionalInt count(Map<String,Object> chat) {
        // Template-only counting cannot measure multimodal embeddings.
        if (mapper.valueToTree(chat.get("messages")).toString().contains("image_url")) return OptionalInt.empty();
        try {
            var input=new LinkedHashMap<String,Object>();
            input.put("messages",chat.get("messages"));
            if(chat.containsKey("tools"))input.put("tools",chat.get("tools"));
            String prompt=post("/apply-template",input).path("prompt").textValue();
            if(prompt==null)return OptionalInt.empty();
            int count=tokens(prompt);
            // Older apply-template endpoints may ignore tools/response_format. Reserve their
            // serialized tokens separately, even when a newer template already includes them.
            for(String key:List.of("tools","response_format"))if(chat.containsKey(key))count=Math.addExact(count,tokens(mapper.writeValueAsString(chat.get(key))));
            return OptionalInt.of(count);
        } catch(InterruptedException e) { Thread.currentThread().interrupt(); throw new com.jarvis.common.ai.AIProviderException("Token counting cancelled",e); }
        catch(Exception e) { return OptionalInt.empty(); }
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
            if(response.statusCode()!=200)throw new java.io.IOException("Tokenizer unavailable");
            return mapper.readTree(body);
        }
    }
}

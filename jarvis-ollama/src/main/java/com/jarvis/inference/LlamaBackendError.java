package com.jarvis.inference;

import com.fasterxml.jackson.databind.JsonNode;
import com.jarvis.common.ai.AIProviderException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Safe projection of a vendor error; raw frames and request text are never retained in the exception. */
public final class LlamaBackendError extends AIProviderException implements com.jarvis.common.ai.GenerationProtocolFailure {
    private final Map<String,Object> details;
    private LlamaBackendError(Map<String,Object> details){super("BACKEND_ERROR: "+details);this.details=Map.copyOf(details);}
    private LlamaBackendError(String prefix,Map<String,Object> details){super(prefix+details);this.details=Map.copyOf(details);}
    public Map<String,Object> details(){return details;}
    @Override public String category(){return String.valueOf(details.getOrDefault("category","BACKEND_ERROR"));}
    /** Non-200 response body, typed like an in-stream error frame (message prefix kept for compatibility). */
    static LlamaBackendError http(int status,JsonNode body,List<String> requestText){
        var frame=body!=null&&body.has("error")?body:new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("error","");
        var details=new LinkedHashMap<String,Object>(from(frame,requestText).details);details.remove("message");details.put("httpStatus",status); // HTTP bodies keep only typed, non-textual fields
        return new LlamaBackendError("BACKEND_HTTP_"+status+": ",details);
    }
    static LlamaBackendError from(JsonNode frame,List<String> requestText){
        JsonNode error=frame.path("error");String original=error.isTextual()?error.asText():error.path("message").asText("");
        var safe=new LinkedHashMap<String,Object>();safe.put("category",category(original));
        safe.put("message",sanitize(original,requestText));
        for(String key:List.of("type","code")){
            var value=error.path(key);
            if(value.isNumber())safe.put(key,value.numberValue());
            else if(value.isTextual())safe.put(key,sanitize(value.asText(),requestText));
        }
        for(String key:List.of("n_ctx","n_prompt_tokens","n_predict"))if(error.path(key).isIntegralNumber())safe.put(key,error.path(key).numberValue());
        try{safe.put("frameSha256",HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(frame.toString().getBytes(StandardCharsets.UTF_8))));}
        catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
        return new LlamaBackendError(safe);
    }
    private static String category(String message){
        String text=message.toLowerCase(Locale.ROOT);
        if(text.contains("out of memory")||text.contains("cuda allocation")||text.contains("cuda error"))return "RESOURCE_ERROR";
        if(text.contains("jinja")||text.contains("chat template")||text.contains("roles must")||text.contains("alternat"))return "CHAT_TEMPLATE_ERROR";
        if(text.contains("context")||text.contains("n_ctx"))return "CONTEXT_ERROR";
        if(text.contains("schema")||text.contains("grammar"))return "SCHEMA_ERROR";
        if(text.contains("tool")||text.contains("function")||text.contains("harmony"))return "TOOL_PROTOCOL_ERROR";
        // Chat-output parsers (e.g. llama.cpp PEG/native tool-call formats) reject generated text that does
        // not match the format implied by the active template and request mode. Not a content error.
        if(text.contains("peg")||text.contains("does not match the expected")||text.contains("failed to parse")||text.contains("parse error"))return "OUTPUT_PARSE_ERROR";
        if(text.contains("slot"))return "SLOT_ERROR";
        return "BACKEND_ERROR";
    }
    static String sanitize(String value,List<String> requestText){
        String text=value.substring(0,Math.min(8192,value.length()));
        // Remove complete lines and overlapping chunks from the actual request if the server echoed them.
        for(String source:requestText){
            if(source==null)continue;
            for(String line:source.split("\\R")){
                if(line.length()>=12&&line.length()<=8192)text=text.replace(line,"[request text redacted]");
                for(int start=0;start+48<=line.length()&&start<8192;start+=24)text=text.replace(line.substring(start,start+48),"[request text redacted]");
            }
        }
        text=text.replaceAll("(?i)data:[^\\s]+","[data URI redacted]")
            .replaceAll("(?i)bearer\\s+[A-Za-z0-9._~+/=-]+","Bearer [redacted]")
            .replaceAll("(?i)(api[_-]?key|access[_-]?token|token|password|secret|authorization)(\\s*[:=]\\s*)[^\\s,;]+","$1$2[redacted]")
            .replaceAll("https?://[^\\s]+","[URL redacted]")
            .replaceAll("(?i)sk-[A-Za-z0-9_-]{8,}","[key redacted]")
            .replaceAll("[A-Za-z0-9+/=_-]{64,}","[long value redacted]")
            .replaceAll("\"[^\"]*\"|'[^']*'|`[^`]*`","[quoted value redacted]")
            .replaceAll("[\\p{Cntrl}]"," ").replaceAll("\\s+"," ").strip();
        return text.substring(0,Math.min(512,text.length()));
    }
}

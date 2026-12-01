package com.jarvis.common.ai;

import java.util.*;
import java.util.function.Consumer;

/** Streams user-facing text, decoding visible JSON only when the backend supports schemas. */
public final class VisibleModelStream {
    private VisibleModelStream(){}
    /** One bounded envelope repair, only while no visible content has been released. */
    public static ModelResponse conversation(AIProvider provider,Brain brain,List<ModelMessage> messages,AIJobType job,Consumer<String> sink,boolean structured){
        return conversation(provider,brain,messages,job,sink,metrics->{},structured);
    }
    public static ModelResponse conversation(AIProvider provider,Brain brain,List<ModelMessage> messages,AIJobType job,Consumer<String> sink,Consumer<Map<String,Object>> metrics,boolean structured){
        return conversation(provider,brain,messages,job,sink,metrics,structured,event->{});
    }
    public static ModelResponse conversation(AIProvider provider,Brain brain,List<ModelMessage> messages,AIJobType job,Consumer<String> sink,Consumer<Map<String,Object>> metrics,boolean structured,Consumer<ModelStreamEvent> observer){
        var input=new ArrayList<>(messages);
        var answer=new StringBuilder();
        var seen=new HashSet<String>();
        long prompt=0,completion=0;
        while(true) {
            if(Thread.currentThread().isInterrupted())throw new AIProviderException("Answer generation cancelled");
            if(!com.jarvis.common.companion.ResourcePressure.heapAvailable(0))throw new com.jarvis.common.companion.IncompleteTaskException("RESOURCE_PRESSURE",answer.toString());
            var response=conversationPart(provider,brain,input,job,sink,metrics,structured,observer);
            prompt+=response.usage().promptTokens();completion+=response.usage().completionTokens();
            boolean limited=Set.of("length","max_tokens").contains(response.finishReason());
            if(!response.content().isBlank() && !seen.add(response.content()))throw new com.jarvis.common.companion.IncompleteTaskException("OUTPUT_NO_PROGRESS",answer.toString());
            answer.append(response.content());
            if(!limited)return new ModelResponse(answer.toString(),response.thinking(),response.toolCalls(),response.finishReason(),
                new ModelUsage((int)Math.min(Integer.MAX_VALUE,prompt),(int)Math.min(Integer.MAX_VALUE,completion),(int)Math.min(Integer.MAX_VALUE,prompt+completion)));
            if(response.content().isBlank())throw new com.jarvis.common.companion.IncompleteTaskException("OUTPUT_NO_PROGRESS",answer.toString());
            // Older emitted text remains with the caller's delivery/persistence layer. Keep only
            // the latest continuation cursor in the next request, preserving the original goal.
            input=new ArrayList<>(messages);
            input.add(ModelMessage.assistant(response.content(),List.of()));
            input.add(ModelMessage.system("Continue the unfinished answer exactly where this last fragment stopped. Return only the remaining text in the same response envelope and language. Do not repeat the fragment or claim any new external operations."));
        }
    }
    private static ModelResponse conversationPart(AIProvider provider,Brain brain,List<ModelMessage> messages,AIJobType job,Consumer<String> sink,Consumer<Map<String,Object>> metrics,boolean structured,Consumer<ModelStreamEvent> observer){
        var input=new ArrayList<>(messages);boolean[] published={false};
        for(int attempt=0;;attempt++)try{
            var pending=new StringBuilder();boolean[] decided={false},jsonCandidate={false};
            var result=generate(provider,brain,input,job,text->{
                if(!decided[0]){pending.append(text);String start=pending.toString().stripLeading();if(start.isEmpty())return;decided[0]=true;jsonCandidate[0]=start.startsWith("{")||start.startsWith("[");if(!jsonCandidate[0]){published[0]=true;sink.accept(pending.toString());pending.setLength(0);}return;}
                if(jsonCandidate[0])pending.append(text);else{published[0]=true;sink.accept(text);}
            },metrics,structured,observer);
            String request=messages.stream().filter(m->m.role().equals("user")).reduce((a,b)->b).map(ModelMessage::content).orElse("");
            if(FinalAnswerGuard.toolArguments(result.content(),List.of(),request))throw new AIProviderException("INVALID_FINAL_ANSWER: tool arguments are not an answer");
            if(!pending.isEmpty()){published[0]=true;sink.accept(pending.toString());}
            return result;
        }catch(RuntimeException failure){
            String code=failure.getMessage()==null?"":failure.getMessage();
            boolean invalid=code.startsWith("Structured visible answer mismatch")||code.startsWith("Incomplete structured answer")||code.startsWith("INVALID_FINAL_ANSWER");
            var protocol=GenerationProtocolFailure.of(failure);
            if(attempt>=1||published[0]||!invalid&&protocol.isEmpty())throw failure;
            if(protocol.isPresent()){
                // The server rejected the output format: say so and how to answer, then retry once.
                org.slf4j.LoggerFactory.getLogger(VisibleModelStream.class).warn("ANSWER_PROTOCOL_REPAIR category={} structured={} cause={}",protocol.get(),structured,code);
                input.add(ModelMessage.system(GenerationProtocolFailure.feedback(protocol.get(),structured?GenerationProtocolFailure.Expected.JSON_OBJECT:GenerationProtocolFailure.Expected.PLAIN_ANSWER)));
                continue;
            }
            input.add(ModelMessage.system("The previous response envelope failed validation and was withheld. Regenerate the complete answer. "
                    +(structured?"Use exactly JSON action DIRECT and answer.":provider.supportsStreamingChat()?"Return ordinary answer text only, without JSON or tool envelopes.":"Use only the native conversation__answer call; no JSON response in content.")
                    +" No external tools were executed; do not claim execution."));
        }
    }
    public static ModelResponse generate(AIProvider provider,Brain brain,List<ModelMessage> messages,AIJobType job,Consumer<String> sink){
        return generate(provider,brain,messages,job,sink,metrics->{});
    }
    public static ModelResponse generate(AIProvider provider,Brain brain,List<ModelMessage> messages,AIJobType job,Consumer<String> sink,Consumer<Map<String,Object>> metrics){
        return generate(provider,brain,messages,job,sink,metrics,true);
    }
    public static ModelResponse generate(AIProvider provider,Brain brain,List<ModelMessage> messages,AIJobType job,Consumer<String> sink,Consumer<Map<String,Object>> metrics,boolean structuredOutput){
        return generate(provider,brain,messages,job,sink,metrics,structuredOutput,event->{});
    }
    private static ModelResponse generate(AIProvider provider,Brain brain,List<ModelMessage> messages,AIJobType job,Consumer<String> sink,Consumer<Map<String,Object>> metrics,boolean structuredOutput,Consumer<ModelStreamEvent> observer){
        if(!structuredOutput)return provider.supportsStreamingChat()?plainAnswer(provider,brain,messages,job,sink,metrics,observer):nativeAnswer(provider,brain,messages,job,sink,metrics);
        if(!provider.supportsStreamingChat())return provider.toolChat(brain,messages,List.of(),job);
        var properties=new LinkedHashMap<String,Object>();properties.put("action",Map.of("type","string","enum",List.of("DIRECT","ANSWER")));properties.put("answer",Map.of("type","string"));
        var schema=Map.<String,Object>of("type","object","properties",properties,"required",List.of("action","answer"),"additionalProperties",false);
        var input=new ArrayList<>(messages);input.add(ModelMessage.system(ResponseGenerationContract.visible(true)));
        long began=System.nanoTime();long[] first={-1,-1,-1};int[] chunks={0};
        var decoder=new JsonAnswerStream(text->{if(first[1]<0)first[1]=(System.nanoTime()-began)/1_000_000;sink.accept(text);if(first[2]<0)first[2]=(System.nanoTime()-began)/1_000_000;chunks[0]++;});
        var response=provider.streamChat(brain,input,List.of(),schema,job,event->{observer.accept(event);if(event.type()==ModelStreamEvent.Type.FIRST_TOKEN&&first[0]<0)first[0]=(System.nanoTime()-began)/1_000_000;if(event.type()==ModelStreamEvent.Type.CONTENT)decoder.accept(event.text());});
        metrics.accept(Map.of("timeToFirstTokenMs",first[0],"timeToFirstVisibleAnswerTokenMs",first[1],"timeToFirstSinkWriteMs",first[2],"generationCompletedMs",(System.nanoTime()-began)/1_000_000,"answerChunks",chunks[0]));
        if(Set.of("length","max_tokens").contains(response.finishReason()) && decoder.action().equals("DIRECT") && !decoder.answer().isBlank())
            return new ModelResponse(decoder.answer(),"",response.toolCalls(),response.finishReason(),response.usage());
        try{
            var parsed=new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.content());
            String action=parsed.path("action").asText().toUpperCase(Locale.ROOT);
            if(!Set.of("DIRECT","ANSWER").contains(action)||!parsed.path("answer").isTextual()||!parsed.path("answer").asText().equals(decoder.answer()))throw new IllegalStateException("Structured visible answer mismatch: action="+action+", parsedAnswerChars="+parsed.path("answer").asText().length()+", decodedAnswerChars="+decoder.answer().length());

            return new ModelResponse(decoder.answer(),"",response.toolCalls(),response.finishReason(),response.usage());
        }catch(java.io.IOException failure){throw new IllegalStateException("Incomplete structured answer",failure);}
    }
    /** Ordinary visible text has no executable tools or synthetic function envelope. */
    private static ModelResponse plainAnswer(AIProvider provider,Brain brain,List<ModelMessage> messages,AIJobType job,Consumer<String> sink,Consumer<Map<String,Object>> metrics,Consumer<ModelStreamEvent> observer){
        var input=new ArrayList<>(messages);
        input.add(ModelMessage.system("ACTIVE_RESPONSE_CONTRACT: visible-text. Return only the user-facing answer as ordinary text/Markdown. No tools are available. Do not print JSON envelopes, tool names, arguments or private reasoning. Backend reasoning belongs only in its separate reasoning channel."));
        long began=System.nanoTime();long[] first={-1,-1};int[] chunks={0};
        var response=provider.streamChat(brain,input,List.of(),Map.of(),job,event->{
            observer.accept(event);
            if(event.type()==ModelStreamEvent.Type.FIRST_TOKEN&&first[0]<0)first[0]=(System.nanoTime()-began)/1_000_000;
            if(event.type()==ModelStreamEvent.Type.CONTENT){if(first[1]<0)first[1]=(System.nanoTime()-began)/1_000_000;sink.accept(event.text());chunks[0]++;}
        });
        if(response.hasToolCalls())throw new AIProviderException("INVALID_FINAL_ANSWER: unexpected native operation in text-only generation");
        metrics.accept(Map.of("timeToFirstTokenMs",first[0],"timeToFirstVisibleAnswerTokenMs",first[1],"generationCompletedMs",(System.nanoTime()-began)/1_000_000,"answerChunks",chunks[0],"deliveryMode","STREAMED_TEXT"));
        return response;
    }
    /** Buffered response envelope for tool-capable models without JSON-schema capability. */
    private static ModelResponse nativeAnswer(AIProvider provider,Brain brain,List<ModelMessage> messages,AIJobType job,Consumer<String> sink,Consumer<Map<String,Object>> metrics){
        String name="conversation__answer";
        var schema=Map.<String,Object>of("type","object","properties",Map.of("answer",Map.of("type","string")),"required",List.of("answer"),"additionalProperties",false);
        var input=new ArrayList<>(messages);input.add(ModelMessage.system(ResponseGenerationContract.visible(false)));
        long began=System.nanoTime();var response=provider.toolChat(brain,input,List.of(new NativeToolDefinition(name,"Deliver the final answer only",schema)),job);
        if(response.toolCalls().size()!=1||!response.toolCalls().getFirst().name().equals(name))throw new AIProviderException("INVALID_FINAL_ANSWER: missing complete native response envelope");
        Object value=response.toolCalls().getFirst().arguments().get("answer");
        if(!(value instanceof String answer)||answer.isBlank())throw new AIProviderException("INVALID_FINAL_ANSWER: empty native response envelope");
        metrics.accept(Map.of("timeToFirstTokenMs",-1,"timeToFirstVisibleAnswerTokenMs",-1,"timeToFirstSinkWriteMs",-1,"generationCompletedMs",(System.nanoTime()-began)/1_000_000,"answerChunks",0,"deliveryMode","BUFFERED_NATIVE_ENVELOPE"));
        // Caller validates the deliverable before publication. Never stream tool argument deltas.
        return new ModelResponse(answer,"",List.of(),response.finishReason(),response.usage());
    }
}

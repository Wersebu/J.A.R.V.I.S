package com.jarvis.common.ai;

import com.jarvis.common.dto.ChatResponse;
import com.jarvis.common.event.ChatEventSink;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;

class VisibleModelStreamTest {
    @Test void toolArgumentJsonIsNeverReleasedAsVisibleAnswer(){
        var visible=new ArrayList<String>();var fake=provider("DIRECT");
        AIProvider payload=new AIProvider(){
            public String provider(){return "test";}public boolean supportsStreamingChat(){return true;}
            public ChatResponse chat(Brain b,String p){throw new UnsupportedOperationException();}
            public void stream(String c,Brain b,String p,ChatEventSink sink){throw new UnsupportedOperationException();}
            public ModelResponse streamChat(Brain b,List<ModelMessage> m,List<NativeToolDefinition> t,Map<String,Object> schema,AIJobType job,Consumer<ModelStreamEvent> sink){
                try{String answer=new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of("name","gmail__search","arguments",Map.of("query","from:PMT","limit",5)));
                    String body=new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of("action","DIRECT","answer",answer));
                    for(int i=0;i<body.length();i++)sink.accept(ModelStreamEvent.content(body.substring(i,i+1)));
                    return new ModelResponse(body,"",List.of(),"stop",new ModelUsage(10,5,15));
                }catch(Exception e){throw new RuntimeException(e);}
            }
        };
        assertThrows(AIProviderException.class,()->VisibleModelStream.conversation(payload,new Brain(BrainType.FAST,"test","m",""),List.of(ModelMessage.user("Sprawdź 5 ostatnich maili od PMT")),AIJobType.CHAT,visible::add,true));
        assertTrue(visible.isEmpty());
    }

    @Test void toolOnlyCapabilityUsesBufferedEnvelopeWithoutReleasingArguments(){
        var visible=new ArrayList<String>();
        var result=VisibleModelStream.generate(provider("ANSWER",false),new Brain(BrainType.FAST,"test","test",""),List.of(),AIJobType.CHAT,visible::add,m->{},false);
        assertEquals("Confirmed facts",result.content());assertFalse(result.hasToolCalls());assertTrue(visible.isEmpty());
    }
    @Test void unexpectedNativeOperationCannotBecomeAnswer(){
        assertThrows(AIProviderException.class,()->VisibleModelStream.generate(provider("TOOLS",false),new Brain(BrainType.FAST,"test","test",""),List.of(),AIJobType.CHAT,t->fail("Argument leak"),m->{},false));
    }
    @Test void legacyAnswerActionStreamsWithoutWaitingForEnvelopeCompletion(){
        var visible=new ArrayList<String>();
        var result=VisibleModelStream.generate(provider("answer"),new Brain(BrainType.FAST,"test","test",""),List.of(),AIJobType.CHAT,visible::add);
        assertEquals("Confirmed facts",result.content());
        assertEquals("Confirmed facts",String.join("",visible));
    }
    @Test void operationalActionIsNeverReleasedAsAnAnswer(){
        var visible=new ArrayList<String>();
        assertThrows(IllegalStateException.class,()->VisibleModelStream.generate(provider("TOOLS"),new Brain(BrainType.FAST,"test","test",""),List.of(),AIJobType.CHAT,visible::add));
        assertTrue(visible.isEmpty());
    }
    @Test void textOnlyAnswerStreamsBeforeGenerationFinishesAndKeepsReasoningSeparate(){
        var chunks=new ArrayList<String>();var observed=new ArrayList<ModelStreamEvent>();
        var provider=new AIProvider(){
            public String provider(){return "test";}public boolean supportsStreamingChat(){return true;}
            public ChatResponse chat(Brain b,String p){throw new UnsupportedOperationException();}
            public void stream(String c,Brain b,String p,ChatEventSink sink){throw new UnsupportedOperationException();}
            public ModelResponse streamChat(Brain b,List<ModelMessage> m,List<NativeToolDefinition> tools,Map<String,Object> schema,AIJobType job,Consumer<ModelStreamEvent> sink){
                assertTrue(tools.isEmpty());assertTrue(schema.isEmpty());
                sink.accept(new ModelStreamEvent(ModelStreamEvent.Type.REASONING,"backend reasoning","",""));
                sink.accept(ModelStreamEvent.content("Hello "));assertEquals(List.of("Hello "),chunks);
                sink.accept(ModelStreamEvent.content("world"));assertEquals(2,chunks.size());
                return new ModelResponse("Hello world","backend reasoning",List.of(),"stop",null);
            }
        };
        var result=VisibleModelStream.conversation(provider,new Brain(BrainType.FAST,"test","m",""),List.of(ModelMessage.user("hello")),AIJobType.CHAT,chunks::add,m->{},false,observed::add);
        assertEquals("Hello world",result.content());assertEquals("Hello world",String.join("",chunks));
        assertTrue(observed.stream().anyMatch(e->e.type()==ModelStreamEvent.Type.REASONING));
    }
    private AIProvider provider(String action){return provider(action,true);}
    private AIProvider provider(String action,boolean streaming){return new AIProvider(){
        public String provider(){return "test";}
        public boolean supportsStreamingChat(){return streaming;}
        public ChatResponse chat(Brain b,String p){throw new UnsupportedOperationException();}
        public void stream(String c,Brain b,String p,ChatEventSink s){throw new UnsupportedOperationException();}
        public ModelResponse toolChat(Brain b,List<ModelMessage> m,List<NativeToolDefinition> t,AIJobType j){
            assertEquals("conversation__answer",t.getFirst().name());
            return new ModelResponse("","",List.of(new ModelToolCall("response",action.equals("TOOLS")?"web__search":"conversation__answer",Map.of("answer","Confirmed facts"))),"tool_calls",new ModelUsage(10,10,20));
        }
        public ModelResponse streamChat(Brain b,List<ModelMessage> m,List<NativeToolDefinition> t,Map<String,Object> schema,AIJobType j,Consumer<ModelStreamEvent> sink){
            String raw="{\"action\":\""+action+"\",\"answer\":\"Confirmed facts\"}";
            for(char c:raw.toCharArray())sink.accept(ModelStreamEvent.content(String.valueOf(c)));
            return new ModelResponse(raw,"",List.of(),"stop",new ModelUsage(10,10,20));
        }
    };}
}

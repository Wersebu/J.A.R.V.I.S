package com.jarvis.core;
import com.jarvis.common.ai.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;
class ConversationEnvelopeRepairTest {
    @Test void conversationRepairsInvalidEnvelopeBeforePublication(){
        var engine=org.mockito.Mockito.mock(AIProvider.class);org.mockito.Mockito.when(engine.supportsStreamingChat()).thenReturn(true);
        var count=new java.util.concurrent.atomic.AtomicInteger();
        org.mockito.Mockito.when(engine.streamChat(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyList(),org.mockito.ArgumentMatchers.anyList(),org.mockito.ArgumentMatchers.anyMap(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any())).thenAnswer(i->{
            String raw="{\"action\":\""+(count.getAndIncrement()==0?"NONE":"DIRECT")+"\",\"answer\":\"Verified answer\"}";
            Consumer<ModelStreamEvent> sink=i.getArgument(5);sink.accept(ModelStreamEvent.content(raw));return new ModelResponse(raw,"",List.of(),"stop",new ModelUsage(1,1,2));
        });
        var visible=new ArrayList<String>();var result=VisibleModelStream.conversation(engine,new Brain(BrainType.FAST,"test","test",""),List.of(),AIJobType.CHAT,visible::add,true);
        assertEquals(2,count.get());assertEquals("Verified answer",result.content());assertEquals(List.of("Verified answer"),visible);
    }
    @Test void conversationNeverRetriesAfterVisibleContentWasPublished(){
        var engine=org.mockito.Mockito.mock(AIProvider.class);org.mockito.Mockito.when(engine.supportsStreamingChat()).thenReturn(true);var count=new java.util.concurrent.atomic.AtomicInteger();
        org.mockito.Mockito.when(engine.streamChat(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyList(),org.mockito.ArgumentMatchers.anyList(),org.mockito.ArgumentMatchers.anyMap(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any())).thenAnswer(i->{
            count.incrementAndGet();Consumer<ModelStreamEvent> sink=i.getArgument(5);sink.accept(ModelStreamEvent.content("{\"action\":\"DIRECT\",\"answer\":\"partial"));
            return new ModelResponse("broken","",List.of(),"stop",new ModelUsage(1,1,2));
        });
        assertThrows(IllegalStateException.class,()->VisibleModelStream.conversation(engine,new Brain(BrainType.FAST,"test","test",""),List.of(),AIJobType.CHAT,t->{},true));assertEquals(1,count.get());
    }
}

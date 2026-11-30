package com.jarvis.tools.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.common.ai.*;
import com.jarvis.common.event.*;
import com.jarvis.tools.*;
import com.jarvis.tools.schema.*;
import com.jarvis.tools.dataset.StoreAuditDatasetService;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.function.Consumer;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class NativeFinalAnswerStreamingTest {
    @Test void existingFinalTurnStreamsBeforeReturningWithoutAnotherGeneration(){run(false,false);}
    @Test void existingOutputLimitContinuationStreamsWithoutReplayingThePrefix(){run(true,false);}
    @Test void toolCallAfterVisibleFinalTextAbortsWithoutExecutingAnotherTool(){run(false,true);}
    private void run(boolean continuation,boolean mixed){
        var provider=mock(AIProvider.class);when(provider.provider()).thenReturn("fake");when(provider.supportsStreamingChat()).thenReturn(true);
        when(provider.toolChat(any(),anyList(),anyList(),any())).thenReturn(new ModelResponse("","",List.of(new ModelToolCall("read","weather__get",Map.of("location","Krakow"))),"tool_calls",null));
        var manager=mock(ToolManager.class);when(manager.findTool(anyString())).thenReturn(Optional.of(mock(JarvisTool.class)));
        when(manager.execute(any())).thenAnswer(i->{ToolRequest r=i.getArgument(0);return new ToolResult(true,"weather","GET",r.requestId(),r.conversationId(),false,List.of(),"Weather read",Map.of("temperature",8),"","",false,"");});
        var registry=mock(ToolRegistry.class);when(registry.definitions()).thenReturn(List.of(new ToolDefinition("weather","Weather",List.of(new ToolOperationDefinition("GET","Read weather",List.of(new ToolArgumentDefinition("location","string",true,"City")),false,ToolSafetyLevel.READ)))));
        var bus=mock(CognitiveEventBus.class);var chunks=new ArrayList<String>();
        doAnswer(i->{if(i.getArgument(0)==CognitiveEventType.ANSWER_TOKEN)chunks.add((String)((Map<?,?>)i.getArgument(4)).get("text"));return null;}).when(bus).publish(any(),anyString(),anyString(),any(),anyMap());
        int[] turns={0};
        when(provider.streamChat(any(),anyList(),anyList(),anyMap(),any(),any())).thenAnswer(i->{
            Consumer<ModelStreamEvent> sink=i.getArgument(5);turns[0]++;
            if(turns[0]==1){sink.accept(ModelStreamEvent.content("Weather "));assertThat(String.join("",chunks)).isEqualTo("Weather ");
                if(mixed)sink.accept(new ModelStreamEvent(ModelStreamEvent.Type.TOOL_ARGUMENTS_DELTA,"{}","another","weather__get"));
                if(continuation)return new ModelResponse("Weather ","",List.of(),"length",null);
            }
            sink.accept(ModelStreamEvent.content("8 C."));
            return new ModelResponse(continuation?"8 C.":"Weather 8 C.","",List.of(),"stop",null);
        });
        var service=new NativeToolLoopService(List.of(provider),manager,q->ToolIntent.NO_TOOL,new ToolRuntimeProperties(true,8,8,2,30,"native"),bus,new ToolRuntimeDebugService(),new ObjectMapper(),new NativeToolSchemaMapper(registry),new StoreAuditDatasetService(bus));
        var request=new ToolCallingRequest("r","c","Read weather in Krakow","Read weather","test",Map.of("semanticOrchestration",true,"workflowTools",List.of("weather__get"),"streamNativeFinalAnswer",true),"Answer from the weather evidence",new Brain(BrainType.FAST,"fake","m",""),com.jarvis.common.knowledge.KnowledgeMode.FAST,List.of());
        if(mixed){var failure=org.junit.jupiter.api.Assertions.assertThrows(com.jarvis.common.companion.IncompleteTaskException.class,()->service.execute(request));assertThat(failure.partialResult()).isEqualTo("Weather ");}
        else {var result=service.execute(request);assertThat(result.finalAnswer()).isEqualTo("Weather 8 C.");assertThat(String.join("",chunks)).isEqualTo(result.finalAnswer());assertThat(turns[0]).isEqualTo(continuation?2:1);}
        verify(provider,times(1)).toolChat(any(),anyList(),anyList(),any());verify(manager,times(1)).execute(any());
    }
    @Test void reasoningToolArgumentsAndNonFinalProtocolJsonNeverBecomeContent(){
        var chunks=new ArrayList<String>();var stream=new NativeAnswerDeltas(chunks::add);
        stream.accept(new ModelStreamEvent(ModelStreamEvent.Type.REASONING,"private","",""));
        stream.accept(ModelStreamEvent.content("{\"type\":\"TOOL_REQUEST\",\"answer\":\"not final\"}"));assertThat(chunks).isEmpty();
        var finalStream=new NativeAnswerDeltas(chunks::add);
        finalStream.accept(ModelStreamEvent.content("{\"type\":\"FINAL_ANSWER\",\"answer\":\"First "));assertThat(chunks).containsExactly("First ");
        finalStream.accept(ModelStreamEvent.content("second\"}"));assertThat(String.join("",chunks)).isEqualTo("First second");
    }
}

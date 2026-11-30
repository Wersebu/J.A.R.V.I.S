package com.jarvis.core;

import com.jarvis.common.ai.*;
import com.jarvis.common.auth.CurrentUserContext;
import com.jarvis.common.dto.ChatRequest;
import com.jarvis.common.event.*;
import com.jarvis.memory.pipeline.*;
import com.jarvis.tools.*;
import com.jarvis.tools.schema.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import java.util.*;
import java.util.function.Consumer;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real pipeline, publication identity and persistence; controlled providers/source, no GPU claim. */
class NativeFinalPipelineTest extends MultiEngineCognitivePipelineTest {
    @MockBean com.jarvis.ollama.ModelMetadataResolver metadata;
    @org.junit.jupiter.api.BeforeEach void modelMetadata(){when(metadata.resolve(anyString())).thenAnswer(i->new com.jarvis.ollama.ModelMetadataResolver.Metadata(i.getArgument(0),"fixture",24576,System.currentTimeMillis()));}
    @MockBean ToolManager tools;
    @MockBean ToolRegistry registry;
    @Autowired com.jarvis.memory.ConversationMemoryService memory;
    @Test void existingNativeFinalGenerationPublishesAndCommitsOnceOnBothEngines()throws Exception{
        when(registry.definitions()).thenReturn(List.of(new ToolDefinition("pc","Read fixture",List.of(new ToolOperationDefinition("READ","Read value",List.of(),false,ToolSafetyLevel.READ)))));
        when(tools.findTool(anyString())).thenReturn(Optional.of(mock(JarvisTool.class)));
        when(tools.execute(any())).thenAnswer(i->{ToolRequest r=i.getArgument(0);return new ToolResult(true,"pc","READ",r.requestId(),r.conversationId(),false,List.of(),"Read complete",Map.of("content","42"),"","",false,"");});
        for(String engine:List.of("ollama","llamacpp")){
            when(manager.selection()).thenReturn(new InferenceControl.Selection(UUID.randomUUID().toString(),engine,"fixture-model",Map.of("contextSize",24576,"parallelSlots",3,"declaredCapabilities",List.of("STRUCTURED_OUTPUT","TOOLS"))));
            AIProvider active=engine.equals("ollama")?ollama:llama;var events=new ArrayList<CognitiveEvent>();int[] nativeCalls={0};
            when(active.toolChat(any(),anyList(),anyList(),any())).thenAnswer(i->{nativeCalls[0]++;return new ModelResponse("","",List.of(new ModelToolCall("read","pc__read",Map.of())),"tool_calls",null);});
            doAnswer(i->{
                List<NativeToolDefinition> offered=i.getArgument(2);Consumer<ModelStreamEvent> sink=i.getArgument(5);
                if(!offered.isEmpty()){
                    nativeCalls[0]++;sink.accept(ModelStreamEvent.content("Wynik: "));
                    assertThat(events.stream().filter(e->e.event()==CognitiveEventType.ANSWER_TOKEN).map(e->e.metadata().get("text"))).containsExactly("Wynik: ");
                    sink.accept(ModelStreamEvent.content("42."));return new ModelResponse("Wynik: 42.","",List.of(),"stop",null);
                }
                String route="{\"action\":\"TOOLS\",\"answer\":\"\",\"families\":[\"pc\"],\"operations\":[\"pc__read\"],\"deliverables\":[]}";
                sink.accept(ModelStreamEvent.content(route));return new ModelResponse(route,"",List.of(),"stop",null);
            }).when(active).streamChat(any(),anyList(),anyList(),anyMap(),any(),any());
            String id=UUID.randomUUID().toString(),conversation="native-final-"+id;
            CurrentUserContext.runAs("engine-test",()->{
                bus.startRequest(id,conversation,events::add);
                try{
                    var result=pipeline.execute(PipelineContext.initial(conversation,id,new ChatRequest(conversation,"Odczytaj wartość z pliku testowego."),null,null));
                    assertThat(result.response()).isEqualTo("Wynik: 42.");assertThat(nativeCalls[0]).isEqualTo(2);
                    var deltas=events.stream().filter(e->e.event()==CognitiveEventType.ANSWER_TOKEN).toList();assertThat(deltas).hasSize(2);
                    var saved=memory.getMessages(conversation).stream().filter(m->m.role()==com.jarvis.common.memory.MessageRole.ASSISTANT).toList();assertThat(saved).hasSize(1);assertThat(saved.getFirst().content()).isEqualTo("Wynik: 42.");
                    for(int n=0;n<deltas.size();n++){assertThat(deltas.get(n).metadata()).containsEntry("persisted",false).containsEntry("index",n+1).containsEntry("messageId",saved.getFirst().id().toString());}
                    assertThat(events.stream().filter(e->e.event()==CognitiveEventType.ANSWER_FINISHED).count()).isEqualTo(1);
                }finally{bus.finishRequest();}
            });
        }
    }
}

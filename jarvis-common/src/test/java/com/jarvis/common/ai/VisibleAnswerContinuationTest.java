package com.jarvis.common.ai;
import com.jarvis.common.dto.ChatResponse;
import com.jarvis.common.event.ChatEventSink;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;
class VisibleAnswerContinuationTest {
 @Test void streamsMoreThanThreeTruncatedFragmentsAndOneCompleteAnswer(){
  var provider=new Stub();var text=new StringBuilder();
  var brain=new Brain(BrainType.FAST,"stub","model","stub","",0L,ReasoningLevel.LOW);
  var result=VisibleModelStream.conversation(provider,brain,List.of(ModelMessage.user("Write the complete report")),AIJobType.CHAT,text::append,true);
  assertEquals("part0 part1 part2 part3 part4 done",result.content());
  assertEquals(result.content(),text.toString());assertEquals(6,provider.calls);assertEquals("stop",result.finishReason());
 }
 private static class Stub implements AIProvider {
  int calls;
  public String provider(){return "stub";}
  public boolean supportsStreamingChat(){return true;}
  public ChatResponse chat(Brain b,String p){throw new UnsupportedOperationException();}
  public void stream(String c,Brain b,String p,ChatEventSink s){throw new UnsupportedOperationException();}
  public ModelResponse streamChat(Brain b,List<ModelMessage> m,List<NativeToolDefinition> t,Map<String,Object> schema,AIJobType j,Consumer<ModelStreamEvent> sink){
   int part=calls++;String text=part<5?"part"+part+" ":"done";
   String raw="{\"action\":\"DIRECT\",\"answer\":\""+text+(part<5?"":"\"}");
   sink.accept(ModelStreamEvent.content(raw));
   return new ModelResponse(raw,"",List.of(),part<5?"length":"stop",new ModelUsage(10,5,15));
  }
 }
}

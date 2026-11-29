package com.jarvis.core;
import com.jarvis.common.ai.*;
import com.jarvis.common.context.KnowledgeContext;
import com.jarvis.common.dto.ChatRequest;
import com.jarvis.common.event.CognitiveEventBus;
import com.jarvis.common.memory.CognitiveMemoryContext;
import com.jarvis.common.prompt.*;
import com.jarvis.core.service.DefaultPromptBuilder;
import com.jarvis.core.workspace.TemporaryWorkspaceProperties;
import com.jarvis.api.service.TemporaryWorkspaceService;
import com.jarvis.ollama.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.beans.factory.ObjectProvider;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Production identity and real budgeting; inference responses are not generated in this suite. */
class ProductionSemanticBudgetTest {
 static String productionIdentity()throws Exception{
  Path base=Path.of("").toAbsolutePath();while(!Files.exists(base.resolve("config/jarvis.md")))base=base.getParent();
  return Files.readString(base.resolve("config/jarvis.md"));
 }
 static DefaultPromptBuilder builder()throws Exception{
  var identity=mock(SystemPromptService.class);when(identity.load()).thenReturn(productionIdentity());
  return new DefaultPromptBuilder(identity,mock(CognitiveEventBus.class),mock(TemporaryWorkspaceService.class),new TemporaryWorkspaceProperties());
 }
 @Test void productionConversationFits8192WithOneAndThreeSlotsPreservingPersonalityAndSafety()throws Exception{
  var builder=builder();String identity=productionIdentity();
  for(int slots:List.of(1,3))for(String text:List.of("test","Cześć, wyjaśnij rekurencję.","Explain recursion briefly.")){
   String prompt=builder.buildConversationPrompt(new ChatRequest("c",text),KnowledgeContext.empty(),CognitiveMemoryContext.empty(),PromptContext.empty());
   assertThat(prompt).contains("# 1. IDENTITY","# 4. COMMUNICATION STYLE","# 9. CRITICAL KNOWLEDGE SAFETY POLICY","# 10. DESTRUCTIVE KNOWLEDGE OPERATIONS","# 35. TOOL LOOP SAFETY","# 38. FINAL PRINCIPLES").doesNotContain("# 20. STORE AUDIT");
   var control=mock(InferenceControl.class,CALLS_REAL_METHODS);when(control.selection()).thenReturn(new InferenceControl.Selection("config","llamacpp","vision.gguf",Map.of("contextSize",slots*8192,"parallelSlots",slots,"maxOutputTokens",2048)));
   ObjectProvider<InferenceControl> engines=mock(ObjectProvider.class);when(engines.getIfAvailable()).thenReturn(control);
   var profiles=new InferenceProfileRegistry(new MockEnvironment());var budget=new ContextBudgetService(new AiContextProperties(24576,2048,0),profiles,null);budget.engines(engines);
   var brain=new Brain(BrainType.FAST,"llamacpp","vision.gguf","");
   var messages=new ArrayList<ModelMessage>();messages.add(ModelMessage.system(prompt));for(int i=0;i<80;i++)messages.add(ModelMessage.user("Historical reference "+i+"x".repeat(500)));messages.add(ModelMessage.user(text));
   var selected=InferenceProfileContext.call("main-conversation",()->budget.prepareWithSchema(brain,AIJobType.MAIN_MODEL,messages,List.of(),Map.of("type","object")));
   assertThat(selected.messages().getFirst().content()).isEqualTo(prompt);assertThat(selected.messages().getLast().content()).isEqualTo(text);
   assertThat(ModelContextBudget.total(selected.messages(),selected.tools())+ModelContextBudget.serialized(Map.of("type","object"))+2048+256).isLessThanOrEqualTo(8192);
   assertThat(selected.messages().size()).isLessThan(messages.size());
   assertThat(builder.buildRoutingPrompt(new ChatRequest("c",text),KnowledgeContext.empty(),CognitiveMemoryContext.empty(),PromptContext.empty())).contains("# 20. STORE AUDIT");
  }
 }
 @Test void orchestrationReservesOnlyItsOwnOutputAndRejectsMandatoryOverflow(){
  var control=mock(InferenceControl.class,CALLS_REAL_METHODS);when(control.selection()).thenReturn(new InferenceControl.Selection("c","llamacpp","model",Map.of("contextSize",24576,"parallelSlots",3,"maxOutputTokens",2048)));
  ObjectProvider<InferenceControl> engines=mock(ObjectProvider.class);when(engines.getIfAvailable()).thenReturn(control);
  var budget=new ContextBudgetService(new AiContextProperties(24576,2048,0),new InferenceProfileRegistry(new MockEnvironment()),null);budget.engines(engines);var brain=new Brain(BrainType.FAST,"llamacpp","model","");
  assertThat(InferenceProfileContext.call("orchestration",()->budget.inputBudget(brain,AIJobType.MAIN_MODEL))).isEqualTo(6912);
  assertThat(InferenceProfileContext.call("main-conversation",()->budget.inputBudget(brain,AIJobType.MAIN_MODEL))).isEqualTo(5888);
  assertThatThrownBy(()->budget.prepare(brain,AIJobType.CHAT,List.of(ModelMessage.system("mandatory".repeat(4000)),ModelMessage.user("test")),List.of())).hasMessageContaining("CONTEXT_BUDGET_EXCEEDED");
 }
 @Test void productionIncident6696TokensKeepsAllInstructionsAndAdaptsOnlyOutput(){
  for(int slots:List.of(1,3)){
   var control=mock(InferenceControl.class,CALLS_REAL_METHODS);when(control.selection()).thenReturn(new InferenceControl.Selection("incident","llamacpp","vision.gguf",Map.of("contextSize",8192*slots,"parallelSlots",slots,"maxOutputTokens",2048)));
   ObjectProvider<InferenceControl> engines=mock(ObjectProvider.class);when(engines.getIfAvailable()).thenReturn(control);
   var budget=new ContextBudgetService(new AiContextProperties(24576,2048,0),new InferenceProfileRegistry(new MockEnvironment()),null);budget.engines(engines);
   var brain=new Brain(BrainType.FAST,"llamacpp","vision.gguf","");
   var messages=List.of(ModelMessage.system("i".repeat(9919)+"s".repeat(8237)+"g".repeat(128)),ModelMessage.system("p".repeat(247)),ModelMessage.user("yo"),ModelMessage.system("e".repeat(181)));
   var tool=new NativeToolDefinition("conversation__answer","Deliver the final answer only",Map.of("type","object","properties",Map.of("answer",Map.of("type","string")),"required",List.of("answer"),"additionalProperties",false));
   assertThat(ModelContextBudget.total(messages,List.of(tool))).isEqualTo(6696);
   var selected=InferenceProfileContext.call("main-conversation",()->budget.prepareWithSchema(brain,AIJobType.MAIN_MODEL,messages,List.of(tool),Map.of()));
   assertThat(selected.messages()).isEqualTo(messages);assertThat(selected.tools()).containsExactly(tool);assertThat(selected.outputBudget()).isEqualTo(1240);
   assertThat(ModelContextBudget.total(selected.messages(),selected.tools())+selected.outputBudget()+256).isEqualTo(8192);
   var small=budget.prepare(brain,AIJobType.MAIN_MODEL,List.of(ModelMessage.system("Identity"),ModelMessage.user("Next request")),List.of());assertThat(small.outputBudget()).isEqualTo(2048);
  }
 }
 @Test void actualProductionIdentityPlusLargeUserSettingsFitsWithoutInstructionTruncation()throws Exception{
  var builder=builder();String identity=builder.buildConversationPrompt(new ChatRequest("c","yo"),KnowledgeContext.empty(),CognitiveMemoryContext.empty(),PromptContext.empty());
  var control=mock(InferenceControl.class,CALLS_REAL_METHODS);when(control.selection()).thenReturn(new InferenceControl.Selection("profile","llamacpp","vision.gguf",Map.of("contextSize",24576,"parallelSlots",3,"maxOutputTokens",2048)));
  ObjectProvider<InferenceControl> engines=mock(ObjectProvider.class);when(engines.getIfAvailable()).thenReturn(control);
  var budget=new ContextBudgetService(new AiContextProperties(24576,2048,0),new InferenceProfileRegistry(new MockEnvironment()),null);budget.engines(engines);
  var messages=List.of(ModelMessage.system(identity+"\nUSER SETTINGS\n"+"u".repeat(8237)),ModelMessage.user("yo"));
  var result=budget.prepareWithSchema(new Brain(BrainType.FAST,"llamacpp","vision.gguf",""),AIJobType.MAIN_MODEL,messages,List.of(),Map.of("type","object"));
  assertThat(result.messages()).isEqualTo(messages);assertThat(result.outputBudget()).isBetween(512,2047);assertThat(ModelContextBudget.total(result.messages(),result.tools())+ModelContextBudget.serialized(Map.of("type","object"))+result.outputBudget()+256).isLessThanOrEqualTo(8192);
 }
}

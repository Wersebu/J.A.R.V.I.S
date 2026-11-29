package com.jarvis.core.service;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class ConversationPromptScopeTest {
 @Test void removesOnlyDecorationAndNormalizesCrlfWithoutLosingInstructionText(){
  String input="Identity.\r\n# ====================\r\n\r\n\r\n# 99. CUSTOM SAFETY\r\nDo not send data.\r\nKeep secrets private.\r\n";
  String result=ConversationPromptScope.withoutExecutionProcedures(input);
  assertThat(result).contains("Identity.","# 99. CUSTOM SAFETY","Do not send data.\nKeep secrets private.").doesNotContain("====","\r","\n\n\n");assertThat(result.length()).isLessThan(input.length());
 }
 @Test void compactUserWrapperRetainsEveryConfiguredInstructionCharacter(){
  var identity=org.mockito.Mockito.mock(com.jarvis.common.prompt.SystemPromptService.class);org.mockito.Mockito.when(identity.load()).thenReturn("Identity and mandatory safety.");
  var auth=org.mockito.Mockito.mock(com.jarvis.memory.auth.JarvisAuthRepository.class);String raw="x".repeat(8000);org.mockito.Mockito.when(auth.settings("owner")).thenReturn(new com.jarvis.memory.auth.UserSettings("owner",raw,java.time.Instant.now()));
  var builder=new DefaultPromptBuilder(identity,org.mockito.Mockito.mock(com.jarvis.common.event.CognitiveEventBus.class),org.mockito.Mockito.mock(com.jarvis.api.service.TemporaryWorkspaceService.class),new com.jarvis.core.workspace.TemporaryWorkspaceProperties(),auth,org.mockito.Mockito.mock(com.jarvis.memory.conversation.ConversationRepository.class));
  com.jarvis.common.auth.CurrentUserContext.runAs("owner",()->{String prompt=builder.buildConversationPrompt(new com.jarvis.common.dto.ChatRequest("c","yo"),com.jarvis.common.context.KnowledgeContext.empty(),com.jarvis.common.memory.CognitiveMemoryContext.empty(),com.jarvis.common.prompt.PromptContext.empty());assertThat(prompt).contains(raw,"Identity and mandatory safety.","Core > user-global > folder > chat history");});
 }
}

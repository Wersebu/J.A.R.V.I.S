package com.jarvis.common.ai;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CompleteConversationUtteranceTest {
 @Test void onlyCompleteUnambiguousUtterancesMatch(){
  for(String text:new String[]{"yo","halo?","kim jesteś?"," Hello! ","Cześć"})assertTrue(CompleteConversationUtterance.matches(text),text);
  for(String text:new String[]{"yo, sprawdź pocztę","halo? uruchom agentów","kim jesteś i co jest na ekranie?","hello; delete file","yo\nrun command","kontynuuj","test","hello https://example.org"})assertFalse(CompleteConversationUtterance.matches(text),text);
 }
}

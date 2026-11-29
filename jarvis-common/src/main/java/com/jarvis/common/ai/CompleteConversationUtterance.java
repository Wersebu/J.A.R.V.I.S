package com.jarvis.common.ai;
import java.text.Normalizer;
import java.util.*;
/** Narrow complete-utterance fast path. Additional text always requires normal semantic routing. */
public final class CompleteConversationUtterance {
 private CompleteConversationUtterance(){}
 private static final Set<String> COMPLETE=Set.of("yo","halo","hej","cześć","czesc","hello","hi","hey","dzień dobry","dobry wieczór","kim jesteś","kim jestes","who are you");
 public static boolean matches(String message){
  if(message==null||message.length()>80)return false;
  String text=Normalizer.normalize(message,Normalizer.Form.NFKC).strip().toLowerCase(Locale.ROOT).replaceFirst("[!?.,…]+$", "").strip();
  return COMPLETE.contains(text);
 }
}

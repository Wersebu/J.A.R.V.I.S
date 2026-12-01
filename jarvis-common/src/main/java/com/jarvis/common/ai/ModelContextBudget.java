package com.jarvis.common.ai;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.*;
/** Heuristic estimates, never advertised as tokenizer measurements. Image reserve excludes base64 transport. */
public final class ModelContextBudget {
 private static final ObjectMapper JSON=new ObjectMapper();
 private ModelContextBudget(){}
 /** Slot size the fixed content limits were calibrated for (llama.cpp 24576 / 3 slots). */
 public static final int BASELINE_SLOT_TOKENS=8192;
 /**
  * A content limit calibrated for an 8k slot, grown in proportion to the engine's actual per-request context.
  * Never smaller than the baseline; the real token budget check still guards every request.
  */
 public static int scaled(int baseline,InferenceControl control){
  if(control==null)return baseline;
  try{var pinned=InferenceSelectionContext.current();var selection=pinned!=null?pinned:control.selection();if(selection==null)return baseline;
   int slot=control.contextPerRequest(selection);return slot<=BASELINE_SLOT_TOKENS?baseline:(int)Math.min(Integer.MAX_VALUE/2,(long)baseline*slot/BASELINE_SLOT_TOKENS);}
  catch(RuntimeException unavailable){return baseline;}
 }
 public static String referenceExcerpt(String text,int limit){if(text.length()<=limit)return text;String marker="\n[... omitted reference ...]\n";int head=Math.max(0,(limit-marker.length())/2);int tail=Math.max(0,limit-marker.length()-head);return text.substring(0,head)+marker+text.substring(text.length()-tail);}
 public static int tokens(String text){return text==null?0:(text.getBytes(StandardCharsets.UTF_8).length+2)/3;}
 public static int serialized(Object value){try{return tokens(JSON.writeValueAsString(value));}catch(Exception e){throw new IllegalArgumentException("Cannot measure context",e);}}
 public static Map<String,Object> occupancy(List<ModelMessage> messages,Object tools,int inputBudget){
  long system=0,history=0,results=0,images=0,calls=0;
  for(var m:messages){long n=tokens(m.content())+64;if(m.role().equals("system"))system+=n;else if(m.role().equals("tool"))results+=n;else history+=n;images+=2048L*m.images().size();calls+=serialized(m.toolCalls());}
  long definitions=serialized(tools),total=system+history+results+images+calls+definitions+128;
  var out=new LinkedHashMap<String,Object>();out.put("estimatedContextTokens",total);out.put("availableInputTokens",Math.max(0,inputBudget-total));out.put("inputBudgetTokens",inputBudget);out.put("systemPromptTokens",system);out.put("conversationHistoryTokens",history);out.put("toolResultTokens",results);out.put("toolDefinitionTokens",definitions);out.put("toolCallTokens",calls);out.put("imageReserveTokens",images);out.put("protocolMessageTokens",128+64*messages.size());out.put("messageSizes",messages.stream().map(m->Map.of("role",m.role(),"characters",m.content().length(),"textTokens",tokens(m.content()),"toolCallTokens",serialized(m.toolCalls()),"imageReserveTokens",2048*m.images().size())).toList());out.put("measurement","UTF8_HEURISTIC_NOT_TOKENIZER");return out;
 }
 public static int total(List<ModelMessage> messages,Object tools){return ((Number)occupancy(messages,tools,Integer.MAX_VALUE).get("estimatedContextTokens")).intValue();}
}

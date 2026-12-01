package com.jarvis.tools.information;
import com.jarvis.tools.*;
import com.jarvis.tools.schema.*;
import org.springframework.stereotype.Service;
import java.net.URI;
import java.time.Instant;
import java.util.*;
/** Official NBP reference rate in PLN; not a live retail/trading quote. */
@Service
public class ExchangeRateTool implements JarvisTool,ToolSchemaProvider {
 private final InformationHttpClient http;
 public ExchangeRateTool(InformationHttpClient http){this.http=http;}
 public String getName(){return "exchange";}
 public String getDescription(){return "Read the latest published official NBP average exchange rate for USD/EUR/etc against PLN. Includes effective publication date. This is a reference rate, not a real-time market or bank buy/sell quote. Use web search for other pairs or trading quotes.";}
 public ToolDefinition definition(){return new ToolDefinition(getName(),getDescription(),List.of(new ToolOperationDefinition("RATE","Latest published NBP table A rate in PLN",List.of(new ToolArgumentDefinition("currency","string",true,"Three-letter currency code, e.g. USD")),false,ToolSafetyLevel.READ)));}
 public ToolResult execute(ToolRequest r){try{
  if(!"RATE".equalsIgnoreCase(r.operation()))throw new IllegalArgumentException("UNKNOWN_OPERATION");String code=Objects.toString(r.arguments().get("currency"),"").toUpperCase(Locale.ROOT);if(!code.matches("[A-Z]{3}")||code.equals("PLN"))throw new IllegalArgumentException("INVALID_CURRENCY");
  URI source=URI.create("https://api.nbp.pl/api/exchangerates/rates/a/"+code.toLowerCase(Locale.ROOT)+"/?format=json");var body=http.get(source);var rate=body.path("rates").path(0);
  if(!body.path("code").asText().equals(code)||!rate.path("mid").isNumber()||rate.path("mid").asDouble()<=0||rate.path("effectiveDate").asText().isBlank())throw new IllegalStateException("INVALID_RATE_RESPONSE");
  return new ToolResult(true,getName(),"RATE",r.requestId(),r.conversationId(),false,List.of(),"Published NBP reference rate",Map.of("base",code,"quote","PLN","rate",rate.path("mid").decimalValue(),"effectiveDate",rate.path("effectiveDate").asText(),"table",rate.path("no").asText(),"source",source.toString(),"retrievedAt",Instant.now().toString(),"rateKind","OFFICIAL_REFERENCE_NOT_LIVE_MARKET"),"","",false,"");
 }catch(Exception e){
  // Distinguish "this currency is not published" from "the service failed": the first concerns one item only.
  String code=Objects.toString(r.arguments().get("currency"),"").toUpperCase(Locale.ROOT);
  boolean notPublished=false,invalid=e instanceof IllegalArgumentException;
  for(Throwable cause=e;cause!=null;cause=cause.getCause())if(String.valueOf(cause.getMessage()).contains("INFORMATION_HTTP_404"))notPublished=true;
  if(notPublished)return new ToolResult(false,getName(),r.operation(),r.requestId(),r.conversationId(),false,List.of(),"Currency not published by NBP",Map.of("currency",code,"availability","NOT_PUBLISHED_IN_NBP_TABLE_A"),"CURRENCY_NOT_PUBLISHED",
    "NBP table A does not publish "+code+". This concerns only "+code+": other currencies are unaffected - report every rate you did obtain. The currency may not exist, may have been withdrawn or replaced, or may be quoted elsewhere; verify its current status (e.g. with web search if available) and explain it. Never substitute a different currency or invent a value.",false,"");
  if(invalid)return new ToolResult(false,getName(),r.operation(),r.requestId(),r.conversationId(),false,List.of(),"Invalid currency request",Map.of("currency",code),"INVALID_CURRENCY","Use a three-letter ISO 4217 code other than PLN, e.g. EUR. Do not invent a value.",false,"");
  return new ToolResult(false,getName(),r.operation(),r.requestId(),r.conversationId(),false,List.of(),"Exchange rate service unavailable",Map.of("currency",code),"EXCHANGE_UNAVAILABLE","The NBP service did not return a verified rate for "+code+". Report other obtained rates; do not invent a value.",false,"");
 }}
}

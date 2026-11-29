package com.jarvis.inference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.net.InetSocketAddress;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class BackendTokenizerTest {
 @Test void residentTemplateIsTokenizedAndUnavailableEndpointsFallBack() throws Exception {
  var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
  server.createContext("/apply-template",e->{byte[] b="{\"prompt\":\"<bos>Hello\"}".getBytes();e.sendResponseHeaders(200,b.length);try(var out=e.getResponseBody()){out.write(b);}});
  server.createContext("/tokenize",e->{byte[] b="{\"tokens\":[1,2,3]}".getBytes();e.sendResponseHeaders(200,b.length);try(var out=e.getResponseBody()){out.write(b);}});
  server.start();
  try {
   var tokenizer=new BackendTokenizer(new ObjectMapper(),new InferenceProperties(null,null,null,server.getAddress().getPort(),false));
   assertEquals(3,tokenizer.count(Map.of("messages",List.of(Map.of("role","user","content","Hello")))).orElseThrow());
   assertEquals(6,tokenizer.count(Map.of("messages",List.of(),"tools",List.of(Map.of("name","read")))).orElseThrow());
   assertTrue(tokenizer.count(Map.of("messages",List.of(Map.of("image_url","x")))).isEmpty());
   server.removeContext("/tokenize");
   assertTrue(tokenizer.count(Map.of("messages",List.of())).isEmpty());
   var fallback=tokenizer.measure(Map.of("messages",List.of()));
   assertEquals("UTF8_HEURISTIC_NOT_TOKENIZER",fallback.source());
   assertEquals("TOKENIZER_HTTP_404",fallback.fallbackReason());assertFalse(fallback.measured());
  }finally{server.stop(0);}
 }
}

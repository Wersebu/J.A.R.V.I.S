package com.jarvis.api.auth;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;
import jakarta.servlet.http.HttpServletRequest;
import static org.assertj.core.api.Assertions.*;
class RequestBodyLimitFilterTest {
    @Test void declaredOversizedJsonIsRejectedBeforeParsing()throws Exception{
        var r=new MockHttpServletRequest("POST","/api/v1/chat");r.setContentType("application/json");r.setContent(new byte[4*1024*1024+1]);var s=new MockHttpServletResponse();
        new RequestBodyLimitFilter().doFilter(r,s,(a,b)->{throw new AssertionError("Body reached parser");});assertThat(s.getStatus()).isEqualTo(413);
    }
    @Test void boundedBodyRemainsReadable()throws Exception{
        var r=new MockHttpServletRequest("POST","/api/v1/chat");r.setContent("{}".getBytes());var s=new MockHttpServletResponse();
        new RequestBodyLimitFilter().doFilter(r,s,(a,b)->assertThat(((HttpServletRequest)a).getInputStream().readAllBytes()).isEqualTo("{}".getBytes()));
    }
    @Test void chunkedOversizedBodyCannotBypassLimit()throws Exception{
        var r=new MockHttpServletRequest("POST","/api/v1/chat"){@Override public long getContentLengthLong(){return -1;}};r.setContent(new byte[4*1024*1024+1]);var s=new MockHttpServletResponse();
        new RequestBodyLimitFilter().doFilter(r,s,(a,b)->((HttpServletRequest)a).getInputStream().readAllBytes());assertThat(s.getStatus()).isEqualTo(413);
    }
}

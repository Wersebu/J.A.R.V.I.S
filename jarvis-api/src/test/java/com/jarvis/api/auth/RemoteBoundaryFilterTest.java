package com.jarvis.api.auth;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.assertj.core.api.Assertions.*;

class RemoteBoundaryFilterTest {
    private MockHttpServletResponse call(RemoteAccessProperties p,String peer,String origin,String proto,String host)throws Exception{
        var r=new MockHttpServletRequest("GET","/api/v1/conversations");r.setRemoteAddr(peer);r.setServerName("localhost");r.setServerPort(8080);
        if(origin!=null)r.addHeader("Origin",origin);if(proto!=null)r.addHeader("X-Forwarded-Proto",proto);if(host!=null)r.addHeader("X-Forwarded-Host",host);
        var s=new MockHttpServletResponse();new RemoteBoundaryFilter(p).doFilter(r,s,(a,b)->s.setStatus(204));return s;
    }
    @Test void defaultPreservesLanButRejectsInternetAndTunnel()throws Exception{
        var p=new RemoteAccessProperties();
        assertThat(call(p,"192.168.100.12",null,null,null).getStatus()).isEqualTo(204);
        assertThat(call(p,"8.8.8.8",null,null,null).getStatus()).isEqualTo(403);
        assertThat(call(p,"127.0.0.1",null,"https","jarvis.example.test").getStatus()).isEqualTo(403);
    }
    @Test void acceptsOnlyConfiguredProxyAndHttpsAuthority()throws Exception{
        var p=new RemoteAccessProperties();p.setEnabled(true);p.setPublicBaseUrl("https://jarvis.example.test");p.validate();
        assertThat(call(p,"127.0.0.1","https://jarvis.example.test","https","jarvis.example.test").getStatus()).isEqualTo(204);
        assertThat(p.trustsProxy("0:0:0:0:0:0:0:1")).isTrue();
        p.setPublicBaseUrl("https://jarvis.example.test/");assertThat(p.getPublicBaseUrl()).isEqualTo("https://jarvis.example.test");
        assertThat(call(p,"192.168.1.10",null,"https","jarvis.example.test").getStatus()).isEqualTo(400);
        assertThat(call(p,"127.0.0.1",null,"http","jarvis.example.test").getStatus()).isEqualTo(400);
        assertThat(call(p,"127.0.0.1",null,"https","attacker.example.test").getStatus()).isEqualTo(400);
        assertThat(call(p,"127.0.0.1","https://attacker.example.test","https","jarvis.example.test").getStatus()).isEqualTo(403);
    }
    @Test void browserOriginMustMatchEvenOnLan()throws Exception{
        var p=new RemoteAccessProperties();
        assertThat(call(p,"192.168.1.2","http://localhost:8080",null,null).getStatus()).isEqualTo(204);
        assertThat(call(p,"192.168.1.2","null",null,null).getStatus()).isEqualTo(403);
        assertThat(call(p,"192.168.1.2","https://evil.test",null,null).getStatus()).isEqualTo(403);
    }
    @Test void validatesConfigAndDoesNotResolveArbitraryHostnames(){
        var p=new RemoteAccessProperties();p.setEnabled(true);p.setPublicBaseUrl("http://example.test");
        assertThatThrownBy(p::validate).isInstanceOf(IllegalStateException.class);
        assertThat(RemoteBoundaryFilter.localAddress("localhost")).isFalse();
        assertThat(RemoteBoundaryFilter.localAddress("127.0.0.1")).isTrue();
    }
    @Test void loginAdmissionHasNoAiUsageQuota(){
        var t=new LoginThrottleFilter();for(int i=0;i<10;i++)assertThat(t.admit("peer",1000)).isTrue();
        assertThat(t.admit("peer",1000)).isFalse();assertThat(t.admit("peer",62000)).isTrue();
    }
}

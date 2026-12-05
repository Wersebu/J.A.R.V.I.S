package com.jarvis.api.websocket;

import com.jarvis.memory.auth.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;
import org.springframework.http.server.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import java.time.Instant;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class WebSocketSessionSecurityTest {
    @Test void ticketIsSingleUsePathBoundAndNeverATokenInTheUrl()throws Exception{
        var auth=mock(JarvisAuthService.class);var user=new UserAccount("u","u@example.test","User","USER",true,Instant.now(),Instant.now());
        when(auth.bearerHash("Bearer secret")).thenReturn("hash");when(auth.authenticateSessionHash("hash")).thenReturn(Optional.of(user));
        when(auth.authenticateSessionHash("")).thenReturn(Optional.empty());
        var tickets=new WebSocketTickets(auth);var r=new MockHttpServletRequest();r.addHeader("Authorization","Bearer secret");
        String ticket=(String)tickets.issue("/ws/jarvis",r).get("ticket");assertThat(tickets.consume(ticket,"/ws/companion")).isEmpty();assertThat(tickets.consume(ticket,"/ws/jarvis")).isEmpty();
        ticket=(String)tickets.issue("/ws/jarvis",r).get("ticket");assertThat(tickets.consume(ticket,"/ws/jarvis")).isPresent();assertThat(tickets.consume(ticket,"/ws/jarvis")).isEmpty();
        var handshake=new JarvisWebSocketAuthInterceptor(auth);ReflectionTestUtils.setField(handshake,"tickets",tickets);
        ReflectionTestUtils.setField(handshake,"access",(com.jarvis.common.auth.UserAccessPolicy)(owner,permission)->false);
        r=new MockHttpServletRequest("GET","/ws/jarvis");r.setQueryString("access_token=secret");var response=new MockHttpServletResponse();
        assertThat(handshake.beforeHandshake(new ServletServerHttpRequest(r),new ServletServerHttpResponse(response),new TextWebSocketHandler(),new HashMap<>())).isFalse();assertThat(response.getStatus()).isEqualTo(401);
    }
    @Test void revocationStopsAnAlreadyConnectedSocketBeforeNextMessage()throws Exception{
        var auth=mock(JarvisAuthService.class);var u=new UserAccount("u","u@example.test","User","USER",true,Instant.now(),Instant.now());when(auth.authenticateSessionHash("hash")).thenReturn(Optional.of(u));
        var session=mock(WebSocketSession.class);when(session.getAttributes()).thenReturn(new HashMap<>(Map.of("jarvis.sessionHash","hash")));when(session.isOpen()).thenReturn(true);
        var handler=mock(WebSocketHandler.class);var guard=new AuthenticatedSocketGuard(auth);
        try{var wrapped=guard.wrap(handler);wrapped.afterConnectionEstablished(session);when(auth.authenticateSessionHash("hash")).thenReturn(Optional.empty());wrapped.handleMessage(session,new TextMessage("{}"));verify(session,atLeastOnce()).close(CloseStatus.POLICY_VIOLATION);verify(handler,never()).handleMessage(any(),any());}finally{guard.stop();}
    }
}

package com.jarvis.api.websocket;

import com.jarvis.memory.auth.JarvisAuthService;
import com.jarvis.memory.auth.UserAccount;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.Map;
import java.util.Optional;

@Component
public class JarvisWebSocketAuthInterceptor implements HandshakeInterceptor {

    private final JarvisAuthService authService;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private WebSocketTickets tickets;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.jarvis.common.auth.UserAccessPolicy access;

    public JarvisWebSocketAuthInterceptor(JarvisAuthService authService) {
        this.authService = authService;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        if (authService.bootstrapRequired()) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }
        String hash=authService.bearerHash(request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION));
        Optional<UserAccount> user = authService.authenticateSessionHash(hash);
        if (user.isEmpty()) {
            String token = UriComponentsBuilder.fromUri(request.getURI()).build().getQueryParams().getFirst("ticket");
            var ticket=tickets==null?Optional.<WebSocketTickets.Ticket>empty():tickets.consume(token,request.getURI().getPath());
            hash=ticket.map(WebSocketTickets.Ticket::sessionHash).orElse("");
            user = authService.authenticateSessionHash(hash);
        }
        if (user.isEmpty()) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }
        if(access!=null&&!access.permits(user.get().id(),"chat")){response.setStatusCode(HttpStatus.FORBIDDEN);return false;}
        attributes.put("jarvis.sessionHash",hash);
        attributes.put("jarvis.userId", user.get().id());
        attributes.put("jarvis.user", user.get());
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {
    }
}

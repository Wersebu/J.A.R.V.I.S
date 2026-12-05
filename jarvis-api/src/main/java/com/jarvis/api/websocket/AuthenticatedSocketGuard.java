package com.jarvis.api.websocket;

import com.jarvis.memory.auth.JarvisAuthService;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import java.util.concurrent.*;

/** Revalidates idle and active sockets; a revoked session closes within one second. */
@Component
public class AuthenticatedSocketGuard {
    private final JarvisAuthService auth;
    @org.springframework.beans.factory.annotation.Value("${jarvis.security.max-open-sockets:64}") private int maxOpenSockets=64;
    @org.springframework.beans.factory.annotation.Value("${jarvis.security.max-user-sockets:8}") private int maxUserSockets=8;
    private final java.util.Set<WebSocketSession> sessions=ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor(r->{var t=new Thread(r,"socket-auth");t.setDaemon(true);return t;});
    public AuthenticatedSocketGuard(JarvisAuthService auth){this.auth=auth;timer.scheduleWithFixedDelay(this::check,1,1,TimeUnit.SECONDS);}
    boolean valid(WebSocketSession s){return auth.authenticateSessionHash(String.valueOf(s.getAttributes().getOrDefault("jarvis.sessionHash",""))).isPresent();}
    private void close(WebSocketSession s){sessions.remove(s);try{s.close(CloseStatus.POLICY_VIOLATION);}catch(Exception ignored){}}
    private void check(){for(var s:sessions)try{if(!s.isOpen()||!valid(s))close(s);}catch(RuntimeException failure){close(s);}}
    private synchronized boolean admit(WebSocketSession s){Object owner=s.getAttributes().get("jarvis.userId");if(sessions.size()>=maxOpenSockets||sessions.stream().filter(x->java.util.Objects.equals(owner,x.getAttributes().get("jarvis.userId"))).count()>=maxUserSockets)return false;sessions.add(s);return true;}
    public WebSocketHandler wrap(WebSocketHandler handler){return new WebSocketHandlerDecorator(handler){
        @Override public void afterConnectionEstablished(WebSocketSession s)throws Exception{if(!valid(s)||!admit(s)){close(s);return;}super.afterConnectionEstablished(s);}
        @Override public void handleMessage(WebSocketSession s,WebSocketMessage<?> m)throws Exception{if(!valid(s)){close(s);return;}super.handleMessage(s,m);}
        @Override public void afterConnectionClosed(WebSocketSession s,CloseStatus status)throws Exception{sessions.remove(s);super.afterConnectionClosed(s,status);}
        @Override public void handleTransportError(WebSocketSession s,Throwable e)throws Exception{close(s);super.handleTransportError(s,e);}
    };}
    @PreDestroy public void stop(){timer.shutdownNow();for(var s:sessions)close(s);}
}

package com.jarvis.api.auth;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.stereotype.Component;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.util.*;

/** A bounded login admission window, independent of AI work or token usage. */
@Component @Order(-190)
public class LoginThrottleFilter extends OncePerRequestFilter {
    private final Map<String,Window> windows=new LinkedHashMap<>();
    private long globalStart; private int globalAttempts;
    private record Window(long start,int attempts){}
    synchronized boolean admit(String peer,long now){
        if(now-globalStart>=60_000){globalStart=now;globalAttempts=0;}
        if(++globalAttempts>120)return false;
        windows.entrySet().removeIf(e->now-e.getValue().start()>=60_000);
        Window w=windows.getOrDefault(peer,new Window(now,0));
        if(w.attempts()>=10||(!windows.containsKey(peer)&&windows.size()>=4096))return false;
        windows.put(peer,new Window(w.start(),w.attempts()+1));return true;
    }
    @Override protected void doFilterInternal(HttpServletRequest r,HttpServletResponse s,FilterChain c)throws ServletException,IOException {
        if(r.getMethod().equals("POST")&&Set.of("/api/v1/auth/login","/api/v1/auth/bootstrap").contains(r.getRequestURI())&&!admit(java.util.Objects.toString(r.getAttribute("jarvis.clientIp"),r.getRemoteAddr()),System.currentTimeMillis())){
            s.setHeader("Retry-After","60");s.sendError(429,"Login temporarily throttled");return;
        }c.doFilter(r,s);
    }
}

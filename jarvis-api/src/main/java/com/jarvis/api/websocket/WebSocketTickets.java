package com.jarvis.api.websocket;

import com.jarvis.memory.auth.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.time.*;
import java.util.*;

@Component @RestController
public class WebSocketTickets {
    public record Ticket(String sessionHash,String path,Instant expiresAt){}
    private final Map<String,Ticket> tickets=new HashMap<>();
    private final JarvisAuthService auth;
    public WebSocketTickets(JarvisAuthService auth){this.auth=auth;}
    @PostMapping("/api/v1/auth/ws-ticket")
    public synchronized Map<String,Object> issue(@RequestParam String path,HttpServletRequest request){
        if(!Set.of("/ws/jarvis","/ws/companion").contains(path))throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        String hash=auth.bearerHash(request.getHeader("Authorization"));
        if(auth.authenticateSessionHash(hash).isEmpty())throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        tickets.entrySet().removeIf(e->e.getValue().expiresAt().isBefore(Instant.now()));
        if(tickets.size()>=4096)throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        String value=UUID.randomUUID()+"-"+UUID.randomUUID();Instant deadline=Instant.now().plusSeconds(30);
        tickets.put(value,new Ticket(hash,path,deadline));return Map.of("ticket",value,"expiresAt",deadline);
    }
    public synchronized Optional<Ticket> consume(String value,String path){Ticket t=tickets.remove(value);return t!=null&&t.path().equals(path)&&t.expiresAt().isAfter(Instant.now())?Optional.of(t):Optional.empty();}
}

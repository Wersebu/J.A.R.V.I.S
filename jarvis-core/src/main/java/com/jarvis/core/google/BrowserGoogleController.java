package com.jarvis.core.google;

import com.jarvis.api.auth.RemoteAccessProperties;
import com.jarvis.common.auth.*;
import com.jarvis.memory.auth.JarvisAuthService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.time.Instant;
import java.util.*;

/** Reuses Core's PKCE, account storage and scope policy; native clients keep their loopback flow. */
@RestController
public class BrowserGoogleController {
    private record Pending(String owner,String hash,GoogleOAuth.Authorization authorization){}
    private final Map<String,Pending> pending=new HashMap<>();
    private final GoogleOAuth oauth;private final JarvisAuthService auth;private final RemoteAccessProperties remote;private final UserAccessPolicy access;
    public BrowserGoogleController(GoogleOAuth oauth,JarvisAuthService auth,RemoteAccessProperties remote,UserAccessPolicy access){this.oauth=oauth;this.auth=auth;this.remote=remote;this.access=access;}
    @PostMapping("/api/v1/auth/google/connect") public synchronized Map<String,String> begin(@RequestParam GoogleService service,HttpServletRequest request){
        String owner=CurrentUserContext.requireAuthenticatedUserId();if(!access.permits(owner,"google"))throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if(!remote.isEnabled())throw new ResponseStatusException(HttpStatus.CONFLICT,"Configure remote HTTPS for browser OAuth; native loopback remains available");
        pending.entrySet().removeIf(e->e.getValue().authorization().deadline().isBefore(Instant.now()));
        if(pending.size()>=256)throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        var a=oauth.begin(owner,service,service.requiredScopes("READ"),remote.getPublicBaseUrl()+"/api/v1/auth/google/callback");
        pending.put(a.state(),new Pending(owner,auth.bearerHash(request.getHeader("Authorization")),a));return Map.of("url",a.url());
    }
    @GetMapping(value="/api/v1/auth/google/callback",produces="text/plain;charset=UTF-8") public String callback(@RequestParam String state,@RequestParam(required=false) String code,@RequestParam(required=false) String error){
        Pending p;synchronized(this){p=pending.remove(state);}
        if(p==null||p.authorization().deadline().isBefore(Instant.now())||auth.authenticateSessionHash(p.hash()).filter(u->u.id().equals(p.owner())).isEmpty()||!access.permits(p.owner(),"google"))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid or expired OAuth state");
        if(error!=null||code==null||code.isBlank())return "Autoryzacja anulowana. Wróć do J.A.R.V.I.S.";
        oauth.complete(p.owner(),p.authorization(),code);return "Połączono konto Google. Wróć do J.A.R.V.I.S.";
    }
}

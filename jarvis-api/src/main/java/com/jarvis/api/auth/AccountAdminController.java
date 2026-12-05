package com.jarvis.api.auth;

import com.jarvis.memory.auth.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.util.*;

@RestController
@RequestMapping("/api/v1/auth/accounts")
public class AccountAdminController {
    private final JarvisAuthService auth;
    public AccountAdminController(JarvisAuthService auth){this.auth=auth;}
    private UserAccount admin(HttpServletRequest request){
        if(request.getAttribute("jarvis.user") instanceof UserAccount u && u.active() && "ADMIN".equals(u.role()))return u;
        throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }
    @GetMapping public Object list(HttpServletRequest r){return auth.accounts(admin(r));}
    @PostMapping("/testers") public Object tester(HttpServletRequest r,@RequestBody AuthController.AuthRequest body){return AuthController.UserResponse.from(auth.createTester(admin(r),body.email(),body.password(),body.displayName()));}
    public record Access(String role,boolean active,Set<String> permissions){}
    public record Password(String password){@Override public String toString(){return "Password[redacted]";}}
    @PutMapping("/{id}") public Object update(HttpServletRequest r,@PathVariable String id,@RequestBody Access a){return auth.manage(admin(r),id,a.role(),a.active(),a.permissions());}
    @PostMapping("/{id}/revoke-sessions") public void revoke(HttpServletRequest r,@PathVariable String id){auth.revokeAll(admin(r),id);}
    @PostMapping("/{id}/password") public void reset(HttpServletRequest r,@PathVariable String id,@RequestBody Password p){auth.resetPassword(admin(r),id,p.password());}
    @ExceptionHandler(IllegalArgumentException.class) @ResponseStatus(HttpStatus.BAD_REQUEST) public Map<String,String> invalid(){return Map.of("error","Invalid account update");}
    @ExceptionHandler(SecurityException.class) @ResponseStatus(HttpStatus.FORBIDDEN) public Map<String,String> denied(){return Map.of("error","Administrator required");}
}

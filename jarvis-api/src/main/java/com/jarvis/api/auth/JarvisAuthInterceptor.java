package com.jarvis.api.auth;

import com.jarvis.common.auth.CurrentUserContext;
import com.jarvis.memory.auth.JarvisAuthService;
import com.jarvis.memory.auth.UserAccount;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.util.Optional;

@Component
public class JarvisAuthInterceptor implements org.springframework.web.servlet.AsyncHandlerInterceptor {

    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.jarvis.common.auth.UserAccessPolicy access;

    private final JarvisAuthService authService;

    public JarvisAuthInterceptor(JarvisAuthService authService) {
        this.authService = authService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws IOException {
        CurrentUserContext.clear();
        String path = request.getRequestURI();
        if (isPublic(path)) {
            return true;
        }
        if (authService.bootstrapRequired()) {
            writeUnauthorized(response, "Bootstrap required.");
            return false;
        }
        Optional<UserAccount> user = authService.authenticateBearer(request.getHeader("Authorization"));
        if (user.isEmpty()) {
            writeUnauthorized(response, "Authentication required.");
            return false;
        }
        String permission = permission(path,request.getMethod());
        if(access!=null && !access.permits(user.get().id(),permission)) {
            response.setStatus(403);response.setContentType("application/json");response.getWriter().write("{\"error\":\"Permission denied\"}");return false;
        }
        CurrentUserContext.set(user.get().id());
        request.setAttribute("jarvis.user", user.get());
        return true;
    }

    @Override public void afterConcurrentHandlingStarted(HttpServletRequest r,HttpServletResponse s,Object h){CurrentUserContext.clear();}

    static String permission(String path,String method) {
        if(path.equals("/api/v1/auth/users")||path.startsWith("/api/v1/auth/accounts"))return "accounts.manage";
        if(path.startsWith("/actuator")||path.startsWith("/api/v1/inference")||path.startsWith("/api/debug")||path.startsWith("/api/v1/debug"))return "system.admin";
        if(path.startsWith("/api/v1/auth/")||path.startsWith("/api/v1/users/me"))return "profile";
        if(path.startsWith("/api/v1/diagnostics/self"))return "diagnostics.self";
        if(path.equals("/api/models")&&method.equals("GET"))return "chat";
        if(path.startsWith("/api/v1/chat")||path.startsWith("/api/v1/conversations")||path.startsWith("/api/v1/folders"))return "chat";
        if(path.startsWith("/api/v1/workspaces"))return "attachments";
        if(path.startsWith("/api/v1/memory/autonomous"))return "memory";
        if(path.startsWith("/api/v1/companion"))return "tasks";
        if(path.startsWith("/api/v1/google"))return "google";
        return "system.admin";
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception exception) {
        CurrentUserContext.clear();
    }

    private boolean isPublic(String path) {
        return path.equals("/api/v1/auth/bootstrap-status")
                || path.equals("/api/v1/auth/bootstrap")
                || path.equals("/api/v1/auth/login")
                || path.equals("/api/v1/auth/google/callback")
                || path.equals("/api/health");
    }

    private void writeUnauthorized(HttpServletResponse response, String message) throws IOException {
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType("application/json");
        response.getWriter().write("{\"error\":\"" + message.replace("\"", "") + "\"}");
    }
}

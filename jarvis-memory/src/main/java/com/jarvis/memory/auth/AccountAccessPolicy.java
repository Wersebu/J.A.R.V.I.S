package com.jarvis.memory.auth;

import com.jarvis.common.auth.UserAccessPolicy;
import org.springframework.stereotype.Service;
import java.util.Set;

@Service
public class AccountAccessPolicy implements UserAccessPolicy {
    public static final Set<String> USER_DEFAULTS = Set.of("chat", "tasks", "memory", "attachments", "profile", "google", "tools.safe", "diagnostics.self");
    public static final Set<String> TESTER_DEFAULTS = Set.of("chat", "tasks", "memory", "attachments", "profile", "tools.safe", "diagnostics.self");
    private final JarvisAuthRepository repository;
    public AccountAccessPolicy(JarvisAuthRepository repository) { this.repository = repository; }
    @Override public boolean permits(String userId, String permission) {
        var user = repository.findUserById(userId).filter(UserAccount::active).orElse(null);
        if (user == null) return false;
        if("AI_TESTER".equals(user.role()) && (permission.equals("system.admin")||permission.equals("accounts.manage")||permission.equals("google")))return false;
        var grants = repository.permissions(userId);
        if (grants.contains("!" + permission)) return false;
        if ("ADMIN".equals(user.role())) return true;
        if (grants.contains(permission) && (!"AI_TESTER".equals(user.role()) || !permission.startsWith("tool:"))) return true;
        if(permission.startsWith("tool:")) {
            var parts=permission.split(":");
            if(parts.length!=3)return false;
            if(Set.of("gmail","calendar","google_tasks").contains(parts[1]))return permits(userId,"google");
            if(Set.of("taskplan","task","output").contains(parts[1]))return permits(userId,"tasks");
            if(Set.of("weather:GET","exchange:RATE","web:SEARCH_WEB","web:READ_WEB_PAGE").contains(parts[1]+":"+parts[2]))return permits(userId,"tools.safe");
            return false;
        }
        return ("AI_TESTER".equals(user.role()) ? TESTER_DEFAULTS : "USER".equals(user.role()) ? USER_DEFAULTS : Set.<String>of()).contains(permission);
    }
}

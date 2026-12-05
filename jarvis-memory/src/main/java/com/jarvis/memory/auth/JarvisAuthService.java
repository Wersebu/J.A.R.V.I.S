package com.jarvis.memory.auth;

import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

@Service
public class JarvisAuthService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Duration SESSION_TTL = Duration.ofDays(14);
    private static final String DUMMY_HASH=PasswordHasher.hash("unusable-"+java.util.UUID.randomUUID());
    private static final org.slf4j.Logger SECURITY=org.slf4j.LoggerFactory.getLogger("jarvis.security");

    private final JarvisAuthRepository repository;
    @org.springframework.beans.factory.annotation.Value("${jarvis.security.test-instance:false}") private boolean testInstance;

    public UserAccount createTester(UserAccount admin,String email,String password,String name){
        requireAdmin(admin);
        if(!testInstance)throw new IllegalArgumentException("AI testers require an isolated test instance");
        validateCredentials(email,password);
        return repository.createUser(email,PasswordHasher.hash(password),name,"AI_TESTER",Instant.now());
    }

    public java.util.List<java.util.Map<String,Object>> accounts(UserAccount admin) { requireAdmin(admin); return repository.accounts(); }
    public java.util.Set<String> permissions(String id) { return repository.permissions(id); }
    public synchronized UserAccount manage(UserAccount admin, String id, String role, boolean active, java.util.Set<String> grants) {
        requireAdmin(admin);
        if (!java.util.Set.of("ADMIN","USER","AI_TESTER").contains(role)) throw new IllegalArgumentException("Invalid role");
        if("AI_TESTER".equals(role)&&!testInstance)throw new IllegalArgumentException("AI testers require an isolated test instance");
        if (admin.id().equals(id)) throw new IllegalArgumentException("Use another administrator to change your own access");
        repository.findUserById(id).orElseThrow(() -> new IllegalArgumentException("Unknown account"));
        if(grants==null || grants.size()>128 || grants.stream().anyMatch(g->!g.matches("!?[a-zA-Z0-9_.:-]{1,120}"))) throw new IllegalArgumentException("Invalid grants");
        repository.savePermissions(id,grants);
        repository.updateAccount(id,role,active,Instant.now());
        repository.revokeSessions(id);
        SECURITY.info("security.account.updated actor={} target={}",admin.id(),id);
        return repository.findUserById(id).orElseThrow();
    }
    public void revokeAll(UserAccount admin,String id) { requireAdmin(admin); repository.revokeSessions(id); }
    public void resetPassword(UserAccount admin,String id,String password) {
        requireAdmin(admin);validateCredentials("reset@example.invalid",password);
        repository.resetPassword(id,PasswordHasher.hash(password),Instant.now());repository.revokeSessions(id);
    }
    private void requireAdmin(UserAccount admin) {
        if(admin==null || repository.findUserById(admin.id()).filter(u->u.active()&&"ADMIN".equals(u.role())).isEmpty())throw new SecurityException("Administrator required");
    }

    public JarvisAuthService(JarvisAuthRepository repository) {
        this.repository = repository;
    }

    public boolean bootstrapRequired() {
        return !repository.hasUsers();
    }

    public synchronized AuthenticatedSession bootstrap(String email, String password, String displayName) {
        if (repository.hasUsers()) {
            throw new IllegalStateException("Bootstrap is already complete.");
        }
        validateCredentials(email, password);
        UserAccount user = repository.createUser(email, PasswordHasher.hash(password), displayName, "ADMIN", Instant.now());
        return issueSession(user);
    }

    /**
     * Lets an administrator add another person (e.g. a family member) with their own conversations,
     * PC bridge and connected accounts. New accounts are never administrators.
     *
     * @param admin the logged-in user creating the account
     * @param email new user's e-mail (login)
     * @param password initial password, at least 8 characters
     * @param displayName name shown in the apps
     * @return the created account
     */
    public UserAccount createUser(UserAccount admin, String email, String password, String displayName) {
        if (admin == null || !"ADMIN".equals(admin.role())) {
            throw new SecurityException("Only an administrator can create accounts.");
        }
        validateCredentials(email, password);
        String normalized = email.strip();
        if (repository.findUserByEmail(normalized).isPresent()) {
            throw new IllegalArgumentException("An account with this e-mail already exists.");
        }
        String name = displayName == null || displayName.isBlank() ? normalized : displayName.strip();
        return repository.createUser(normalized, PasswordHasher.hash(password), name, "USER", Instant.now());
    }

    public AuthenticatedSession login(String email, String password) {
        if(email==null||email.length()>320||password==null||password.length()>1024)throw new IllegalArgumentException("Invalid email or password.");
        UserAccount user = repository.findUserByEmail(email).orElse(null);
        if(user==null){PasswordHasher.matches(password,DUMMY_HASH);SECURITY.warn("security.login.failed");throw new IllegalArgumentException("Invalid email or password.");}
        if("AI_TESTER".equals(user.role())&&!testInstance)throw new IllegalArgumentException("Invalid email or password.");
        String hash = repository.passwordHash(user.id())
                .orElseThrow(() -> new IllegalArgumentException("Invalid email or password."));
        if (!PasswordHasher.matches(password, hash)) {
            SECURITY.warn("security.login.failed");
            throw new IllegalArgumentException("Invalid email or password.");
        }
        repository.updateLastLogin(user.id(), Instant.now());
        SECURITY.info("security.login.success user={}",user.id());
        return issueSession(user);
    }

    public Optional<UserAccount> authenticateBearer(String header) {
        String token = bearer(header);
        if (token.isBlank()) {
            return Optional.empty();
        }
        return authenticateSessionHash(tokenHash(token));
    }

    public Optional<UserAccount> authenticateSessionHash(String hash) { return repository.findUserBySessionTokenHash(hash,Instant.now()).filter(u->testInstance||!"AI_TESTER".equals(u.role())); }
    public String bearerHash(String header) { String token=bearer(header);return token.isBlank()?"":tokenHash(token); }

    public void logout(String header) {
        String token = bearer(header);
        if (!token.isBlank()) {
            repository.deleteSession(tokenHash(token));
        }
    }

    public String tokenHash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception exception) {
            throw new IllegalStateException("Could not hash session token", exception);
        }
    }

    private AuthenticatedSession issueSession(UserAccount user) {
        byte[] tokenBytes = new byte[32];
        RANDOM.nextBytes(tokenBytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes);
        Instant now = Instant.now();
        Instant expiresAt = now.plus(SESSION_TTL);
        String sessionId = repository.createSession(user.id(), tokenHash(token), now, expiresAt);
        return new AuthenticatedSession(token, sessionId, user, expiresAt);
    }

    private String bearer(String header) {
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return "";
        }
        return header.substring(7).strip();
    }

    private void validateCredentials(String email, String password) {
        if (email == null || email.length()>320 || !email.contains("@")) {
            throw new IllegalArgumentException("Valid email is required.");
        }
        if (password == null || password.length() < 8 || password.length()>1024) {
            throw new IllegalArgumentException("Password must contain at least 8 characters.");
        }
    }
}

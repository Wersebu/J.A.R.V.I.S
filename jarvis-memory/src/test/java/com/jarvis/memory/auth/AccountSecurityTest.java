package com.jarvis.memory.auth;

import com.jarvis.memory.cognitive.MemoryProperties;
import com.jarvis.memory.sqlite.*;
import com.jarvis.common.auth.CurrentUserContext;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;
import static org.assertj.core.api.Assertions.*;

class AccountSecurityTest {
    @TempDir Path root;
    @Test void permissionsPersistAndAccountChangesRevokeEverySession(){
        var factory=new SQLiteConnectionFactory(new MemoryProperties(root.resolve("auth.db").toString(),3,null,null,null,null));
        new SQLiteMemoryInitializer(factory).afterPropertiesSet();var repo=new SQLiteJarvisAuthRepository(factory);var auth=new JarvisAuthService(repo);var policy=new AccountAccessPolicy(repo);
        var admin=auth.bootstrap("admin@example.test","admin-password","Admin").user();
        var user=auth.createUser(admin,"user@example.test","user-password","User");
        var session=auth.login(user.email(),"user-password");
        assertThat(policy.permits(user.id(),"chat")).isTrue();assertThat(policy.permits(user.id(),"system.admin")).isFalse();
        assertThat(policy.permits(user.id(),"tool:taskplan:CREATE")).isTrue();assertThat(policy.permits(user.id(),"tool:shell:EXEC")).isFalse();
        assertThatThrownBy(()->auth.manage(user,user.id(),"ADMIN",true,Set.of())).isInstanceOf(SecurityException.class);
        auth.manage(admin,user.id(),"USER",true,Set.of("tool:custom:READ","!chat","!tool:taskplan:CREATE"));
        assertThat(auth.authenticateBearer("Bearer "+session.token())).isEmpty();
        assertThat(policy.permits(user.id(),"chat")).isFalse();assertThat(policy.permits(user.id(),"tool:taskplan:CREATE")).isFalse();assertThat(policy.permits(user.id(),"tool:custom:READ")).isTrue();
        var restarted=new JarvisAuthService(new SQLiteJarvisAuthRepository(factory));assertThat(restarted.permissions(user.id())).contains("!chat");
        auth.manage(admin,user.id(),"USER",false,Set.of());assertThatThrownBy(()->auth.login(user.email(),"user-password")).isInstanceOf(IllegalArgumentException.class);
        auth.manage(admin,user.id(),"USER",true,Set.of());auth.resetPassword(admin,user.id(),"replacement-password");
        assertThatThrownBy(()->auth.login(user.email(),"user-password")).isInstanceOf(IllegalArgumentException.class);assertThat(auth.login(user.email(),"replacement-password")).isNotNull();
    }
    @Test void testerAndOwnersHaveSeparateNamespaces(){
        var f=new SQLiteConnectionFactory(new MemoryProperties(root.resolve("isolation.db").toString(),3,null,null,null,null));new SQLiteMemoryInitializer(f).afterPropertiesSet();
        var r=new SQLiteJarvisAuthRepository(f);var a=new JarvisAuthService(r);var admin=a.bootstrap("admin@example.test","admin-password","Admin").user();
        var tester=r.createUser("prime@example.test",PasswordHasher.hash("prime-password"),"PRIME","AI_TESTER",Instant.now());var p=new AccountAccessPolicy(r);
        assertThat(p.permits(tester.id(),"chat")).isTrue();assertThat(p.permits(tester.id(),"google")).isFalse();assertThat(p.permits(tester.id(),"tool:gmail:READ")).isFalse();assertThat(p.permits(tester.id(),"system.admin")).isFalse();
        assertThatThrownBy(()->a.login(tester.email(),"prime-password")).isInstanceOf(IllegalArgumentException.class);
        r.createSession(tester.id(),a.tokenHash("old-test-token"),Instant.now(),Instant.now().plusSeconds(60));assertThat(a.authenticateBearer("Bearer old-test-token")).isEmpty();assertThat(a.authenticateSessionHash(a.tokenHash("old-test-token"))).isEmpty();
        var conversations=new SQLiteConversationRepository(f);var messages=new SQLiteConversationMessageRepository(f);
        try{CurrentUserContext.set(admin.id());conversations.createIfAbsent("private",Instant.now());CurrentUserContext.set(tester.id());assertThat(conversations.find("private")).isEmpty();assertThat(messages.getAllMessages("private")).isEmpty();}finally{CurrentUserContext.clear();}
        var folder=r.createFolder(admin.id(),"Private","secret",Instant.now());assertThat(r.folder(tester.id(),folder.id())).isEmpty();
    }
}

package com.jarvis.api.auth;

import com.jarvis.memory.auth.*;
import com.jarvis.memory.cognitive.MemoryProperties;
import com.jarvis.memory.sqlite.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.util.ReflectionTestUtils;
import java.nio.file.Path;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class RemoteAuthIntegrationTest {
    @TempDir Path root;
    @Test void realSqliteLoginThroughProxyAndProtectedEndpoints()throws Exception{
        var f=new SQLiteConnectionFactory(new MemoryProperties(root.resolve("auth.db").toString(),3,null,null,null,null));new SQLiteMemoryInitializer(f).afterPropertiesSet();var repo=new SQLiteJarvisAuthRepository(f);var auth=new JarvisAuthService(repo);
        var admin=auth.bootstrap("admin@example.test","admin-password","Admin").user();auth.createUser(admin,"user@example.test","user-password","User");var userToken=auth.login("user@example.test","user-password").token();
        var interceptor=new JarvisAuthInterceptor(auth);ReflectionTestUtils.setField(interceptor,"access",new AccountAccessPolicy(repo));
        var remote=new RemoteAccessProperties();remote.setEnabled(true);remote.setPublicBaseUrl("https://jarvis.example.test");remote.validate();
        var mvc=MockMvcBuilders.standaloneSetup(new AuthController(auth),new AccountAdminController(auth)).addInterceptors(interceptor).addFilters(new RemoteBoundaryFilter(remote),new LoginThrottleFilter()).build();
        mvc.perform(post("/api/v1/auth/login").with(r->{r.setRemoteAddr("127.0.0.1");return r;}).header("X-Forwarded-Proto","https").header("X-Forwarded-Host","jarvis.example.test").contentType("application/json").content("{\"email\":\"user@example.test\",\"password\":\"user-password\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.accessToken").isString());
        mvc.perform(get("/api/v1/auth/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/auth/me").header("Authorization","Bearer "+userToken)).andExpect(status().isOk()).andExpect(jsonPath("$.email").value("user@example.test"));
        mvc.perform(get("/api/v1/auth/accounts").header("Authorization","Bearer "+userToken)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/auth/logout").header("Authorization","Bearer "+userToken)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/auth/me").header("Authorization","Bearer "+userToken)).andExpect(status().isUnauthorized());
    }
}

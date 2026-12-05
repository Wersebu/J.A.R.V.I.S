package com.jarvis.core.google;
import com.jarvis.api.auth.RemoteAccessProperties;
import com.jarvis.common.auth.*;
import com.jarvis.memory.auth.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
class BrowserGoogleSecurityTest {
    @Test void callbackIsBoundToInitiatingOwnerAndCannotBeReplayed(){
        var oauth=mock(GoogleOAuth.class);var auth=mock(JarvisAuthService.class);UserAccessPolicy access=(u,p)->u.equals("alice");var remote=new RemoteAccessProperties();remote.setEnabled(true);remote.setPublicBaseUrl("https://jarvis.example.test");
        var authorization=new GoogleOAuth.Authorization(GoogleService.GMAIL,"https://accounts.google.test/consent","unguessable-state","https://jarvis.example.test/api/v1/auth/google/callback","pkce-verifier",Instant.now().plusSeconds(300));
        when(oauth.begin(eq("alice"),eq(GoogleService.GMAIL),anySet(),eq(authorization.redirectUri()))).thenReturn(authorization);
        when(auth.bearerHash("Bearer secret")).thenReturn("hash");when(auth.authenticateSessionHash("hash")).thenReturn(Optional.of(new UserAccount("alice","a@example.test","Alice","USER",true,Instant.now(),Instant.now())));
        var c=new BrowserGoogleController(oauth,auth,remote,access);var request=new MockHttpServletRequest();request.addHeader("Authorization","Bearer secret");
        try{CurrentUserContext.set("alice");assertThat(c.begin(GoogleService.GMAIL,request)).containsKey("url");}finally{CurrentUserContext.clear();}
        assertThat(c.callback("unguessable-state","code",null)).contains("Połączono");verify(oauth).complete("alice",authorization,"code");
        assertThatThrownBy(()->c.callback("unguessable-state","code",null)).isInstanceOf(ResponseStatusException.class);
    }
    @Test void testerCannotStartConsentAndUnknownCallbackCannotChooseAUser(){
        var oauth=mock(GoogleOAuth.class);var c=new BrowserGoogleController(oauth,mock(JarvisAuthService.class),new RemoteAccessProperties(),(u,p)->false);
        try{CurrentUserContext.set("prime");assertThatThrownBy(()->c.begin(GoogleService.GMAIL,new MockHttpServletRequest())).isInstanceOf(ResponseStatusException.class);}finally{CurrentUserContext.clear();}
        assertThatThrownBy(()->c.callback("foreign-state","code",null)).isInstanceOf(ResponseStatusException.class);verifyNoInteractions(oauth);
    }
}

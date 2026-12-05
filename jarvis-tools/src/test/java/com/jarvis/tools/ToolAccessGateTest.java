package com.jarvis.tools;
import com.jarvis.common.auth.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
class ToolAccessGateTest {
    @Test void modelCannotUseArgumentsToGrantItselfHostAccess(){
        var host=mock(JarvisTool.class);when(host.getName()).thenReturn("host");var manager=new DefaultToolManager(List.of(host));
        UserAccessPolicy policy=(owner,permission)->owner.equals("admin");ReflectionTestUtils.setField(manager,"userAccessPolicy",policy);
        try{CurrentUserContext.set("prime");var request=new ToolRequest("host","SHELL","conversation","request","test","",Map.of("userId","admin","role","ADMIN","permissions",List.of("system.admin")));
            assertThatThrownBy(()->manager.execute(request)).isInstanceOf(SecurityException.class);verify(host,never()).execute(any());
        }finally{CurrentUserContext.clear();}
    }
}

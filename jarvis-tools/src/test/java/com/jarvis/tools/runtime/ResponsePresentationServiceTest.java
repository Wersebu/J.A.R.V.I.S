package com.jarvis.tools.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.common.auth.CurrentUserContext;
import com.jarvis.common.companion.*;
import com.jarvis.tools.ToolResult;
import com.jarvis.tools.taskplan.DynamicPlanService;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ResponsePresentationServiceTest {
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    final InMemoryCompanionStore store=new InMemoryCompanionStore();
    final ResponsePresentationService service=new ResponsePresentationService(store,json);
    String source(){
        var plans=new DynamicPlanService(store,json);plans.register("alice","worker","RUNNING");
        String receipt=plans.recordEvidence("alice","worker","exchange","RATE",true).evidenceRef();
        service.retain("alice","worker",new ToolResult(true,"exchange","RATE","request","execution",false,List.of(),"Confirmed",Map.of("base","USD","quote","PLN","rate",new BigDecimal("4.2"),"effectiveDate","2026-11-30","source","https://api.nbp.pl/rate","access_token","DO_NOT_PUBLISH","executionEvidenceRef",receipt),"","",false,""));return receipt;
    }
    void worker(String owner,Runnable body){CurrentUserContext.runAs(owner,()->TaskExecutionContext.run("worker",()->AgentScope.run(new AgentScope.Scope("root","root",1,Set.of("presentation__compose"),true),body)));}
    @Test void valuesAreResolvedFromBackendEvidenceAndSurviveReplayWithoutDuplicateNodes(){
        String receipt=source();worker("alice",()->{
            service.compose("CurrencyRate",receipt,"","Kurs dolara");service.compose("CurrencyRate",receipt,"","Kurs dolara");
            var first=service.prepare("alice","root","conversation","task-group/group","message","Plain text fallback");
            var tree=json.valueToTree(first);assertEquals(1,tree.path("components").size());var node=tree.path("components").get(0);
            assertEquals(new BigDecimal("4.2"),node.path("data").path("rate").decimalValue());assertFalse(node.path("data").has("access_token"));
            assertTrue(node.path("actions").toString().contains("OPEN_SOURCE"));assertEquals("Plain text fallback",tree.path("textFallback").asText());
            assertEquals(json.valueToTree(first),json.valueToTree(service.prepare("alice","root","conversation","task-group/group","message","Do not replace canonical fallback")));
        });
        assertTrue(service.find("bob","message").isEmpty());
    }
    @Test void fakeReceiptsOtherOwnersUnsupportedCodeAndInventedChartShapesAreRejected(){
        String receipt=source();worker("bob",()->assertThrows(IllegalArgumentException.class,()->service.compose("CurrencyRate",receipt,"","No access")));
        worker("alice",()->{
            assertThrows(IllegalArgumentException.class,()->service.compose("CurrencyRate","fabricated","","Fake"));
            assertThrows(IllegalArgumentException.class,()->service.compose("JavaScript",receipt,"","alert(1)"));
            assertThrows(IllegalArgumentException.class,()->service.compose("LineChart",receipt,"/rate","No history exists"));
            assertThrows(IllegalArgumentException.class,()->service.compose("Metric",receipt,"/invented","No invented data"));
            assertThrows(IllegalArgumentException.class,()->service.compose("Progress",receipt,"/rate","A rate is not progress"));
            assertThrows(IllegalArgumentException.class,()->service.compose("Text",receipt,"/access_token","No secret"));
        });
        assertTrue(store.all("response-component").isEmpty());
    }
}

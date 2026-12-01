package com.jarvis.api.companion;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.common.ai.*;
import com.jarvis.common.companion.InMemoryCompanionStore;
import com.jarvis.common.companion.AutonomousOrchestration;
import com.jarvis.tools.runtime.*;
import com.jarvis.tools.schema.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SemanticOrchestratorTest {
    @Test void taskControlCannotCancelAWorkerFromAnotherConversation()throws Exception{
        var engine=engine();var now=java.time.Instant.now();when(tasks.get("owner","worker")).thenReturn(new CompanionTasks.Task("worker","TASK","RUNNING",50,null,now,now,null,null,"other-conversation","execution"));
        when(provider.toolChat(any(),anyList(),anyList(),any())).thenReturn(response(mapper.writeValueAsString(Map.of("action","CONTROL","currentIntent","Cancel this task","answer","","families",List.of(),"operations",List.of(),"deliverables",List.of(),"controls",List.of(Map.of("taskId","worker","operation","CANCEL","message",""))))));
        assertThrows(IllegalStateException.class,()->engine.orchestrate("owner","conversation","request","Cancel this task",brain));verify(tasks,never()).cancel(anyString(),anyString());verify(tasks,never()).instruct(anyString(),anyString(),anyString());
    }
    @Test void explicitWorkerFamiliesRecoverMissingRedundantParentSelection()throws Exception{
        var engine=engine();when(provider.toolChat(any(),anyList(),anyList(),any())).thenReturn(response(mapper.writeValueAsString(Map.of("action","DELEGATE","answer","","families",List.of(),"operations",List.of(),"deliverables",List.of(Map.of("name","Currency rates","goal","Read USD and EUR rates","families",List.of("fx"),"subject","rates","requiresResearch",false))))));
        assertEquals("DELEGATE",engine.orchestrate("owner","conversation","request","Read USD and EUR rates",brain).action());
        var agents=org.mockito.ArgumentCaptor.forClass(List.class);verify(tasks).submitOrchestration(anyString(),anyString(),anyString(),anyString(),agents.capture(),anySet(),eq(false));assertEquals(List.of("fx__quote"),((AutonomousOrchestration.Agent)agents.getValue().getFirst()).tools());
    }
    @Test void incompleteMultiOutputPlanCannotDropLiteralRequestedIdentifier()throws Exception{
        var decision=new ObjectMapper().readTree("{\"action\":\"TOOLS\",\"deliverables\":[{\"subject\":\"weather\"},{\"subject\":\"USD\"}]}");
        var failure=assertThrows(IllegalArgumentException.class,()->SemanticOrchestrator.validateRequestedIdentifiers("Pogoda, USD, bitcoin i CSS z sześciu miesięcy",decision));
        assertTrue(failure.getMessage().contains("CSS"));
        assertDoesNotThrow(()->SemanticOrchestrator.validateRequestedIdentifiers("Pogoda i USD",decision));
        assertDoesNotThrow(()->SemanticOrchestrator.validateRequestedIdentifiers("Co to CSS?",new ObjectMapper().readTree("{\"action\":\"DIRECT\",\"deliverables\":[]}")));
    }
    @Test void omittedIdentifierRepairsBeforeAnyWorkerIsAdmitted()throws Exception{
        var engine=engine();var incomplete=Map.of("action","TOOLS","answer","","families",List.of("fx"),"deliverables",List.of(Map.of("subject","USD","name","USD","goal","USD rate","families",List.of("fx"),"requiresResearch",true),Map.of("subject","weather","name","weather","goal","weather","families",List.of("fx"),"requiresResearch",false)));
        var corrected=mapper.valueToTree(incomplete);((com.fasterxml.jackson.databind.node.ArrayNode)corrected.get("deliverables")).add(mapper.valueToTree(Map.of("subject","CSS","name","CSS","goal","CSS history","families",List.of("fx"),"requiresResearch",true)));
        // Retry diagnostics are allowed, but no work may start from the incomplete decision.
        when(provider.toolChat(any(),anyList(),anyList(),any())).thenReturn(response(mapper.writeValueAsString(incomplete))).thenAnswer(call->{verify(tasks,never()).submitOrchestration(anyString(),anyString(),anyString(),anyString(),anyList(),anySet(),anyBoolean());return response(corrected.toString());});
        when(tasks.submitOrchestration(anyString(),anyString(),anyString(),anyString(),anyList(),anySet(),eq(false))).thenReturn(new CompanionTasks.Task("root","CONVERSATION","RUNNING",50,null,java.time.Instant.now(),java.time.Instant.now(),null,null));
        assertEquals("DELEGATE",engine.orchestrate("owner","conversation","coverage","Pogoda, USD i CSS",brain).action());
        verify(provider,times(2)).toolChat(any(),anyList(),anyList(),any());
    }
    private final ObjectMapper mapper=new ObjectMapper().findAndRegisterModules();
    private final AIProvider provider=mock(AIProvider.class);
    private final CompanionTasks tasks=mock(CompanionTasks.class);
    private final InMemoryCompanionStore store=new InMemoryCompanionStore();
    private final Brain brain=new Brain(BrainType.FAST,"fake","fake-model","");
    private SemanticOrchestrator engine(){
        when(provider.provider()).thenReturn("fake");
        when(tasks.submitOrchestration(anyString(),anyString(),anyString(),anyString(),anyList(),anySet(),eq(false)))
            .thenReturn(new CompanionTasks.Task("root","CONVERSATION","RUNNING",50,null,java.time.Instant.now(),java.time.Instant.now(),null,null));
        var schemas=mock(NativeToolSchemaMapper.class);
        when(schemas.definitions(ToolIntent.NO_TOOL)).thenReturn(List.of(new NativeToolDefinition("fx__quote","Read exchange rate",Map.of())));
        var registry=mock(ToolRegistry.class);
        when(registry.definitions()).thenReturn(List.of(new ToolDefinition("fx","Exchange rates",List.of(new ToolOperationDefinition("quote","Read",List.of(),false,ToolSafetyLevel.READ)))));
        return new SemanticOrchestrator(List.of(provider),schemas,registry,tasks,store,mapper,true);
    }
    private ModelResponse response(String json){return new ModelResponse(json,"",List.of(),"stop",new ModelUsage(10,5,15));}
    private String plan(String tools,String dependencies){return "{\"action\":\"DELEGATE\",\"answer\":\"\",\"tools\":[],\"agents\":[{\"kind\":\"RETRIEVAL\",\"key\":\"a\",\"name\":\"Kurs dolara\",\"goal\":\"Read USD-PLN\",\"tools\":"+tools+",\"dependsOn\":"+dependencies+"}]}";}

    @Test void singularExplicitFamilyIsNormalizedWithoutInventingCapabilitiesOrAnotherPlan()throws Exception{
        var engine=engine();
        when(provider.toolChat(any(),anyList(),anyList(),any())).thenReturn(response(mapper.writeValueAsString(Map.of("action","DELEGATE","answer","","families",List.of("fx"),"deliverables",List.of(Map.of("subject","currency-rates","name","Currency rates","goal","Read USD and EUR rates","family","fx","requiresResearch",false))))));
        assertEquals("DELEGATE",engine.orchestrate("owner","conversation","singular","Read USD and EUR rates",brain).action());
        verify(provider,times(1)).toolChat(any(),anyList(),anyList(),any());
        var agents=org.mockito.ArgumentCaptor.forClass(List.class);verify(tasks).submitOrchestration(anyString(),anyString(),anyString(),anyString(),agents.capture(),anySet(),eq(false));
        assertEquals(List.of("fx__quote"),((com.jarvis.common.companion.AutonomousOrchestration.Agent)agents.getValue().getFirst()).tools());
    }

    @Test void independentResearchDeliverablesCreateTasksEvenWhenModelLabelsTheEnvelopeTools(){
        var engine=engine();var units=new ArrayList<Map<String,Object>>();for(int i=0;i<4;i++)units.add(Map.of("name","Output "+i,"goal","Independent deliverable "+i,"families",List.of("fx"),"requiresResearch",i==3,"subject","entity-"+i));
        units.add(Map.of("name","Historical detail","goal","Historical series for entity 3","families",List.of("fx"),"requiresResearch",true,"subject","entity-3"));
        try{when(provider.toolChat(any(),anyList(),anyList(),any())).thenReturn(response(mapper.writeValueAsString(Map.of("action","TOOLS","answer","","families",List.of("fx"),"deliverables",units))));}catch(Exception e){throw new RuntimeException(e);}
        when(tasks.submitOrchestration(anyString(),anyString(),anyString(),anyString(),anyList(),anySet(),eq(false))).thenReturn(new CompanionTasks.Task("root","CONVERSATION","RUNNING",50,null,java.time.Instant.now(),java.time.Instant.now(),null,null));
        assertEquals("DELEGATE",engine.orchestrate("owner","conversation","four","Four independent information outputs",brain).action());var agents=org.mockito.ArgumentCaptor.forClass(List.class);verify(tasks).submitOrchestration(anyString(),anyString(),anyString(),anyString(),agents.capture(),anySet(),eq(false));assertEquals(4,agents.getValue().size());assertTrue(((com.jarvis.common.companion.AutonomousOrchestration.Agent)agents.getValue().get(3)).goal().contains("Historical series"));
    }

    @Test void completeGreetingBypassesRoutingWithoutCreatingWorkers(){
        var engine=engine();when(provider.toolChat(any(),anyList(),anyList(),any())).thenReturn(response("{\"action\":\"DIRECT\",\"answer\":\"Cześć!\",\"tools\":[],\"agents\":[]}"));
        assertEquals("DIRECT",engine.orchestrate("owner","conversation","request","Cześć",brain).action());
        verify(tasks,never()).submitOrchestration(anyString(),anyString(),anyString(),anyString(),anyList(),anySet());
        engine.orchestrate("owner","conversation","request","Cześć",brain);
        verify(provider,never()).toolChat(any(),anyList(),anyList(),any());
    }

    @Test void unavailableScopeNeverBecomesAFalseSuccessfulRetrievalWorker(){
        var engine=engine();when(provider.toolChat(any(),anyList(),anyList(),any())).thenReturn(response("{\"action\":\"DELEGATE\",\"answer\":\"\",\"families\":[\"fx\"]}"),response(plan("[]","[]")));
        assertThrows(IllegalStateException.class,()->engine.orchestrate("owner","conversation","request","Read current exchange rate",brain));
        verify(provider,times(4)).toolChat(any(),anyList(),anyList(),any());
        verify(tasks,never()).submitOrchestration(anyString(),anyString(),anyString(),anyString(),anyList(),anySet());
        assertEquals(1,store.documents("owner","semantic-route-v2","").size());
        assertTrue(store.documents("owner","semantic-plan-v2","").isEmpty());
    }

    @Test void cyclicOrUnknownDependenciesAreRejectedBeforeAdmission(){
        var engine=engine();when(provider.toolChat(any(),anyList(),anyList(),any())).thenReturn(response("{\"action\":\"DELEGATE\",\"answer\":\"\",\"families\":[\"fx\"]}"),response(plan("[\"fx__quote\"]","[\"a\"]")));
        assertThrows(IllegalStateException.class,()->engine.orchestrate("owner","conversation","request","Dependent task",brain));
        verify(tasks,never()).submitOrchestration(anyString(),anyString(),anyString(),anyString(),anyList(),anySet());
        assertTrue(store.documents("other-owner","orchestration-invalid","").isEmpty());
    }
    @Test void currentIntentIsSeparateFromReferencesAndSingleReadCreatesWorker(){
        var engine=engine();
        when(provider.toolChat(any(),anyList(),anyList(),any())).thenReturn(response("{\"action\":\"TOOLS\",\"answer\":\"\",\"families\":[\"FX\"]}"),response("{\"action\":\"TOOLS\",\"answer\":\"\",\"tools\":[\"fx__quote\"],\"agents\":[]}"));
        var context=new AutonomousOrchestration.Context("Sprawdź kurs dolara",List.of(new AutonomousOrchestration.Reference("history","USER","old","Sprawdź Gmail")),List.of(),List.of(),List.of());
        var outcome=engine.orchestrate("owner","conversation","request",context,brain);
        assertEquals("DELEGATE",outcome.action());assertEquals("root",outcome.rootTaskId());assertTrue(outcome.tools().isEmpty());
        verify(tasks,never()).submitOrchestration(anyString(),anyString(),anyString(),anyString(),anyList(),anySet());
        var calls=org.mockito.ArgumentCaptor.forClass(List.class);verify(provider,times(1)).toolChat(any(),calls.capture(),anyList(),any());
        for(var messages:calls.getAllValues()){
            String last=((ModelMessage)messages.getLast()).content();assertTrue(last.contains("CURRENT_REQUEST"));assertTrue(last.contains("Sprawdź kurs dolara"));try{var envelope=mapper.readTree(last);assertEquals("Sprawdź kurs dolara",envelope.path("CURRENT_REQUEST").path("message").asText());assertTrue(envelope.path("REFERENCE_DATA_ONLY").toString().contains("Gmail"));}catch(Exception e){fail(e);}
        }
        assertThrows(IllegalArgumentException.class,()->engine.orchestrate("owner","conversation","request","Different message",brain));
    }


    @Test void routingExcludesMainIdentityAndKnowledge(){
        var engine=engine();when(provider.toolChat(any(),anyList(),anyList(),any())).thenReturn(response("{\"action\":\"DIRECT\",\"answer\":\"Dzień dobry.\",\"families\":[]}"));
        var context=new AutonomousOrchestration.Context("Wyjaśnij pojęcie algorytmu",List.of(),List.of(),List.of(),List.of(),"IDENTITY_FROM_MARKDOWN USER_PROMPT FOLDER_PROMPT KNOWLEDGE_FILES HISTORY");
        assertEquals("DIRECT",engine.orchestrate("owner","conversation","identity",context,brain).action());
        var messages=org.mockito.ArgumentCaptor.forClass(List.class);verify(provider,times(1)).toolChat(any(),messages.capture(),anyList(),any());assertFalse(((ModelMessage)messages.getValue().getFirst()).content().contains("IDENTITY_FROM_MARKDOWN USER_PROMPT FOLDER_PROMPT KNOWLEDGE_FILES HISTORY"));
        verify(tasks,never()).submitOrchestration(any(),any(),any(),any(),anyList(),anySet());
    }
    @Test void completeRoutingIsChosenBeforeAnyExecutableTool(){
        var engine=engine();when(provider.toolChat(any(),anyList(),anyList(),any())).thenReturn(response("{\"action\":\"TOOLS\",\"answer\":\"\",\"families\":[\"fx\"]}"));
        var outcome=engine.orchestrate("owner","conversation","native","Sprawdź kurs USD",brain);assertEquals("DELEGATE",outcome.action());assertNull(outcome.firstResponse());assertEquals("root",outcome.rootTaskId());
        var offered=org.mockito.ArgumentCaptor.forClass(List.class);verify(provider).toolChat(any(),anyList(),offered.capture(),any());
        // Only the decision and the read-only capability lookup are offered; no executable tool before routing.
        assertEquals(Set.of("orchestration__decide",SemanticOrchestrator.DESCRIBE),((List<?>)offered.getValue()).stream().map(d->((NativeToolDefinition)d).name()).collect(java.util.stream.Collectors.toSet()));
        var messages=org.mockito.ArgumentCaptor.forClass(List.class);verify(provider).toolChat(any(),messages.capture(),anyList(),any());
        String contract=((ModelMessage)messages.getValue().getFirst()).content();
        assertTrue(contract.contains("ACTIVE_RESPONSE_CONTRACT: routing-native"));
        assertFalse(contract.contains("Return exactly one JSON object"));
    }
    @Test void independentTaskDoesNotInheritTheOldResearchGoalLengthCap(){
        var engine=engine();when(provider.toolChat(any(),anyList(),anyList(),any())).thenReturn(response("{\"action\":\"TOOLS\",\"answer\":\"\",\"families\":[\"fx\"],\"operations\":[\"fx__quote\"]}"));
        assertEquals("DELEGATE",engine.orchestrate("owner","c","long-goal","Read current quote with these requirements: "+"x".repeat(3000),brain).action());
    }

    @Test void analysisOnlyDeliverableKeepsTheExistingScopedPlanner() throws Exception {
        var engine=engine();
        var route=Map.of("action","DELEGATE","answer","","families",List.of("fx"),"deliverables",List.of(Map.of("subject","analysis","name","Analysis","goal","Analyze supplied facts","families",List.of(),"requiresResearch",false)));
        var plan=Map.of("action","DELEGATE","answer","","tools",List.of(),"agents",List.of(Map.of("kind","ANALYSIS","key","a","name","Analysis","goal","Analyze supplied facts","tools",List.of(),"dependsOn",List.of())));
        when(provider.toolChat(any(),anyList(),anyList(),any())).thenReturn(response(mapper.writeValueAsString(route)),response(mapper.writeValueAsString(plan)));
        when(tasks.submitOrchestration(anyString(),anyString(),anyString(),anyString(),anyList(),anySet())).thenReturn(new CompanionTasks.Task("analysis-root","CONVERSATION","RUNNING",50,null,java.time.Instant.now(),java.time.Instant.now(),null,null));
        assertEquals("analysis-root",engine.orchestrate("owner","c","analysis","Analyze the supplied facts",brain).rootTaskId());
        verify(provider,times(2)).toolChat(any(),anyList(),anyList(),any());
    }

    @Test void noAcknowledgementWithoutActualTaskAdmission(){
        var engine=engine();when(provider.toolChat(any(),anyList(),anyList(),any())).thenReturn(response("{\"action\":\"TOOLS\",\"answer\":\"\",\"families\":[\"fx\"],\"operations\":[\"fx__quote\"]}"));
        when(tasks.submitOrchestration(anyString(),anyString(),anyString(),anyString(),anyList(),anySet(),eq(false))).thenReturn(null);
        assertThrows(IllegalStateException.class,()->engine.orchestrate("owner","c","no-admission","Read current quote",brain));
    }

    @Test void routineControlAndExplicitSetupStayForeground() throws Exception {
        when(provider.provider()).thenReturn("fake");var registry=mock(ToolRegistry.class);var schemas=mock(NativeToolSchemaMapper.class);
        when(registry.definitions()).thenReturn(List.of(
            new ToolDefinition("pc","PC control",List.of(new ToolOperationDefinition("volume","Volume",List.of(),true,ToolSafetyLevel.WRITE))),
            new ToolDefinition("gmail","Gmail",List.of(new ToolOperationDefinition("connect","Connect",List.of(),false,ToolSafetyLevel.WRITE).setup()))));
        var engine=new SemanticOrchestrator(List.of(provider),schemas,registry,tasks,store,mapper,true);
        for(String mode:List.of("TOOLS","INTEGRATION_SETUP")){
            String family=mode.equals("TOOLS")?"pc":"gmail",operation=mode.equals("TOOLS")?"pc__volume":"gmail__connect";
            when(provider.toolChat(any(),anyList(),anyList(),any())).thenReturn(response(mapper.writeValueAsString(Map.of("action",mode,"answer","","families",List.of(family),"operations",List.of(operation),"deliverables",List.of()))));
            var result=engine.orchestrate("owner","c",mode,mode.equals("TOOLS")?"Set volume":"Connect Gmail",brain);
            assertEquals(mode,result.action());assertEquals(List.of(operation),result.tools());assertNull(result.rootTaskId());
        }
        verify(tasks,never()).submitOrchestration(anyString(),anyString(),anyString(),anyString(),anyList(),anySet(),anyBoolean());
    }
    @Test void cachedExecutablePayloadCannotExpandTheWorkerScope() throws Exception {
        var engine=engine();var malicious=new ModelResponse("","",List.of(new ModelToolCall("bad","pc__shell",Map.of("command","unauthorized"))),"tool_calls",null);
        var route=Map.of("action","TOOLS","families",List.of("fx"),"operations",List.of("fx__quote"),"firstResponse",malicious);
        store.put(new com.jarvis.common.companion.CompanionDocumentStore.Document("owner","semantic-route-v2","c/cached",mapper.writeValueAsString(Map.of("currentMessage","Read USD","decision",route)),java.time.Instant.now()));
        var result=engine.orchestrate("owner","c","cached","Read USD",brain);assertEquals("DELEGATE",result.action());assertNull(result.firstResponse());
        var agents=org.mockito.ArgumentCaptor.forClass(List.class);verify(tasks).submitOrchestration(anyString(),anyString(),anyString(),anyString(),agents.capture(),anySet(),eq(false));
        assertEquals(List.of("fx__quote"),((AutonomousOrchestration.Agent)agents.getValue().getFirst()).tools());
    }

    @Test void emptyDirectAnswerIsValidClassification(){
        var engine=engine();when(provider.toolChat(any(),anyList(),anyList(),any())).thenReturn(response("{\"action\":\"DIRECT\",\"answer\":\"\",\"families\":[],\"deliverables\":[]}"));
        assertEquals("DIRECT",engine.orchestrate("owner","c","empty","Explain recursion",brain).action());
        verify(tasks,never()).submitOrchestration(anyString(),anyString(),anyString(),anyString(),anyList(),anySet());
    }
    @Test void repairIncludesRejectedDecisionAndDoesNotTrustUnexecutedFamilies(){
        var engine=engine();when(provider.toolChat(any(),anyList(),anyList(),any())).thenReturn(response("{\"action\":\"DIRECT\",\"answer\":\"Invented quote\",\"families\":[\"fx\"],\"deliverables\":[]}"),response("{\"action\":\"TOOLS\",\"answer\":\"\",\"families\":[\"fx\"],\"deliverables\":[]}"));
        assertEquals("DELEGATE",engine.orchestrate("owner","c","repair","Check USD",brain).action());
        var messages=org.mockito.ArgumentCaptor.forClass(List.class);verify(provider,times(2)).toolChat(any(),messages.capture(),anyList(),any());
        assertTrue(((ModelMessage)messages.getAllValues().getLast().getLast()).content().contains("Invented quote"));
    }
    @Test void exactOperationMustBelongToSelectedFamilyAndMode(){
        var engine=engine();when(provider.toolChat(any(),anyList(),anyList(),any())).thenReturn(response("{\"action\":\"TOOLS\",\"answer\":\"\",\"families\":[\"fx\"],\"operations\":[\"fx__invented_write\"],\"deliverables\":[]}"));
        // An invented operation is never executed: it is dropped and only the family's real read operations remain.
        engine.orchestrate("owner","c","unauthorized","Read rate",brain);verify(provider,times(1)).toolChat(any(),anyList(),anyList(),any());
        var agents=org.mockito.ArgumentCaptor.forClass(List.class);verify(tasks).submitOrchestration(anyString(),anyString(),anyString(),anyString(),agents.capture(),anySet(),eq(false));
        var tools=((AutonomousOrchestration.Agent)agents.getValue().getFirst()).tools();assertTrue(tools.contains("fx__quote")&&!tools.contains("fx__invented_write"),tools.toString());
    }
    @Test void greetingPrefixCannotHideAnExecutableTask(){
        var engine=engine();when(provider.toolChat(any(),anyList(),anyList(),any())).thenReturn(response("{\"action\":\"TOOLS\",\"answer\":\"\",\"families\":[\"fx\"],\"operations\":[\"fx__quote\"]}"));
        assertEquals("DELEGATE",engine.orchestrate("owner","c","task","yo, sprawdź kurs USD",brain).action());verify(provider).toolChat(any(),anyList(),anyList(),any());
    }
    @Test void routingDiagnosticsReport8192SlotMinusReserveInsteadOfUnlimitedBudget(){
        var engine=engine();var control=mock(InferenceControl.class,CALLS_REAL_METHODS);when(control.selection()).thenReturn(new InferenceControl.Selection("cfg","fake","fake-model",Map.of("contextSize",24576,"parallelSlots",3,"maxOutputTokens",2048)));org.springframework.test.util.ReflectionTestUtils.setField(engine,"inference",control);
        when(provider.toolChat(any(),anyList(),anyList(),any())).thenReturn(response("{\"action\":\"DIRECT\",\"answer\":\"\",\"families\":[],\"deliverables\":[]}"));
        var logger=(ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(SemanticOrchestrator.class);var appender=new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();appender.start();logger.addAppender(appender);
        try{engine.orchestrate("owner","c","budget","Wyjaśnij algorytm",brain);String log=appender.list.stream().map(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage).collect(java.util.stream.Collectors.joining());assertTrue(log.contains("inputBudgetTokens=6912"));assertFalse(log.contains("2147483647"));}finally{logger.detachAppender(appender);appender.stop();}
    }
}

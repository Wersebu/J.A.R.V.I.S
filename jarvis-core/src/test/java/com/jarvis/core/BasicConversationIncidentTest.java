package com.jarvis.core;

import com.fasterxml.jackson.databind.*;
import com.jarvis.api.service.TemporaryWorkspaceService;
import com.jarvis.common.ai.*;
import com.jarvis.common.context.KnowledgeContext;
import com.jarvis.common.dto.ChatRequest;
import com.jarvis.common.event.CognitiveEventBus;
import com.jarvis.common.memory.*;
import com.jarvis.common.model.ActiveModelService;
import com.jarvis.common.prompt.*;
import com.jarvis.core.service.DefaultPromptBuilder;
import com.jarvis.core.workspace.TemporaryWorkspaceProperties;
import com.jarvis.inference.*;
import com.jarvis.knowledge.vault.KnowledgeVaultService;
import com.jarvis.knowledge.vault.index.StoredDocument;
import com.jarvis.knowledge.vault.read.*;
import com.jarvis.memory.pipeline.*;
import com.jarvis.ollama.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Production routing, prompt building, context policy, tokenizer HTTP and generation HTTP.
 * The backend responses/token arrays are controlled fixtures, not a live model benchmark. */
class BasicConversationIncidentTest {
    @Test void retrievedGroundingIsNotPartOfMandatoryIdentityOrUserSettings() throws Exception {
        var identity=mock(SystemPromptService.class);when(identity.load()).thenReturn(ProductionSemanticBudgetTest.productionIdentity()+"\nUSER_STYLE_KEEP");
        var builder=new DefaultPromptBuilder(identity,mock(CognitiveEventBus.class),mock(TemporaryWorkspaceService.class),new TemporaryWorkspaceProperties());
        var knowledge=new KnowledgeContext("workflows/Pliki.md\n"+"g".repeat(4719),List.of(),1,4719,1600,false,0);
        var parts=builder.buildConversationMessages(new ChatRequest("c","kim jesteś?"),knowledge,CognitiveMemoryContext.empty(),PromptContext.empty());
        assertThat(parts).hasSize(2);
        assertThat(parts.getFirst().role()).isEqualTo("system");
        assertThat(parts.getFirst().content()).contains("USER_STYLE_KEEP","# 1. IDENTITY","# 9. CRITICAL KNOWLEDGE SAFETY POLICY").doesNotContain("workflows/Pliki.md","KNOWLEDGE BASE");
        assertThat(parts.getLast().role()).isEqualTo("user");
        assertThat(parts.getLast().content()).startsWith("[OPTIONAL_GROUNDING_REFERENCE").contains("workflows/Pliki.md");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={true,false})
    void yoThenKimJestesThenHaloReachModelWithoutFilesWorkflow(boolean structured) throws Exception {
        var json=new ObjectMapper();var calls=new ArrayList<String>();var requests=new ArrayList<JsonNode>();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/apply-template",e->{calls.add("template");var input=json.readTree(e.getRequestBody());
            byte[] data=json.writeValueAsBytes(Map.of("prompt",input.path("messages").toString()));e.sendResponseHeaders(200,data.length);try(var out=e.getResponseBody()){out.write(data);}});
        server.createContext("/tokenize",e->{calls.add("tokenize");var input=json.readTree(e.getRequestBody());
            var tokens=json.createArrayNode();for(int i=0;i<input.path("content").asText().length()/4+16;i++)tokens.add(1);
            byte[] data=json.writeValueAsBytes(Map.of("tokens",tokens));e.sendResponseHeaders(200,data.length);try(var out=e.getResponseBody()){out.write(data);}});
        server.createContext("/v1/chat/completions",e->{calls.add("generation");var request=json.readTree(e.getRequestBody());requests.add(request);
            String answer=json.writeValueAsString(Map.of("action","DIRECT","answer","Jestem J.A.R.V.I.S. Słucham."));
            Map<String,Object> delta=request.has("tools")?Map.of("tool_calls",List.of(Map.of("index",0,"id","answer","type","function","function",Map.of("name","conversation__answer","arguments",json.writeValueAsString(Map.of("answer","Jestem J.A.R.V.I.S. Słucham.")))))):Map.of("content",answer);
            String frame="data: "+json.writeValueAsString(Map.of("choices",List.of(Map.of("index",0,"delta",delta,"finish_reason",request.has("tools")?"tool_calls":"stop"))))+"\n\ndata: [DONE]\n\n";
            byte[] data=frame.getBytes(StandardCharsets.UTF_8);e.getResponseHeaders().set("Content-Type","text/event-stream");e.sendResponseHeaders(200,data.length);try(var out=e.getResponseBody()){out.write(data);}});
        server.start();
        try {
            var properties=new InferenceProperties(null,null,null,server.getAddress().getPort(),false);
            var selection=new InferenceControl.Selection("incident","llamacpp","model",Map.of("contextSize",8192,"parallelSlots",1,"maxOutputTokens",512,"timeoutSeconds",5,"declaredCapabilities",structured?List.of("STRUCTURED_OUTPUT"):List.of("TOOLS")));
            var manager=mock(InferenceEngineManager.class);when(manager.selection()).thenReturn(selection);when(manager.contextPerRequest(any())).thenReturn(8192);
            var beans=new StaticListableBeanFactory();beans.addBean("engine",manager);
            var budget=new ContextBudgetService(new AiContextProperties(8192,512,0),new InferenceProfileRegistry(new MockEnvironment()),null);budget.engines(beans.getBeanProvider(InferenceControl.class));
            var tokenizer=new BackendTokenizer(json,properties);ReflectionTestUtils.setField(budget,"tokenizer",tokenizer);
            var gate=new EngineAccessGate();try(var lease=gate.exclusive()){ReflectionTestUtils.invokeMethod(gate,"activate","llamacpp");}
            var engine=new LlamaCppInferenceEngine(json,properties,manager,gate);engine.budgets(budget);ReflectionTestUtils.setField(engine,"tokenizer",tokenizer);
            var vault=mock(KnowledgeVaultService.class);when(vault.active()).thenReturn(true);
            Path root=Path.of("").toAbsolutePath();while(!Files.exists(root.resolve("docs/vault/workflows/Pliki.md")))root=root.getParent();
            String file=Files.readString(root.resolve("docs/vault/workflows/Pliki.md"));
            Map<String,Object> metadata=new org.yaml.snakeyaml.Yaml().load(file.split("---",3)[1]);
            var candidate=new WorkflowCandidate("files","workflows/Pliki.md",String.valueOf(metadata.get("title")),"active","1","",1600,1,1,List.of());
            var document=new StoredDocument("files",candidate.path(),candidate.title(),"workflow","active","",(List<String>)metadata.get("tags"),(List<String>)metadata.get("aliases"),"1","","frontmatter","hash",4719,0,50,1600,"",StoredDocument.INDEXED,"",List.of(),true);
            when(vault.findWorkflows(anyString(),eq(false))).thenReturn(List.of(candidate));when(vault.indexedDocument(candidate.path())).thenReturn(Optional.of(document));
            var router=new WorkflowRouter(vault);var routers=new StaticListableBeanFactory();routers.addBean("router",router);
            var retrieval=new KnowledgeRetrievalStage(routers.getBeanProvider(WorkflowRouter.class));
            var bus=mock(CognitiveEventBus.class);var identity=mock(SystemPromptService.class);
            when(identity.load()).thenReturn(ProductionSemanticBudgetTest.productionIdentity()+"\nUSER_STYLE_KEEP\n"+"u".repeat(8237));
            var builder=new DefaultPromptBuilder(identity,bus,mock(TemporaryWorkspaceService.class),new TemporaryWorkspaceProperties());
            var factory=mock(PromptContextFactory.class);when(factory.create(anyString(),any(),any(),anyList())).thenReturn(PromptContext.empty());
            var prompts=new PromptBuilderStage(builder,factory,bus);
            var execution=new ModelExecutionStage(List.of(engine),mock(ToolTriggerStrategy.class),mock(MainModelActionParser.class),bus,mock(ActiveModelService.class),mock(AttachmentRetrievalIntentDetector.class));
            var history=new ArrayList<ConversationMessage>();var brain=new Brain(BrainType.FAST,"llamacpp","model","","",0,ReasoningLevel.LOW,"incident");
            for(String message:List.of("yo","kim jesteś?","halo?")) {
                var context=PipelineContext.initial("incident","request-"+requests.size(),new ChatRequest("incident",message),e->{},e->{}).withConversation(history).withExecution(null,brain);
                var routed=retrieval.execute(context);
                assertThat(routed.metadata()).as(message).containsEntry("workflowRouting","none");
                assertThat(routed.retrievalResult().documents()).as(message).isEmpty();
                var prepared=prompts.execute(routed.withKnowledgeContext(KnowledgeContext.empty())).withMetadata("semanticConversationOnly",true);
                int before=calls.size();
                var result=InferenceSelectionContext.call(selection,()->execution.execute(prepared));
                assertThat(result.response()).as(message).contains("J.A.R.V.I.S.");
                assertThat(calls.subList(before,calls.size())).contains("tokenize","generation");
                assertThat(calls.subList(before,calls.size()).indexOf("tokenize")).isLessThan(calls.subList(before,calls.size()).indexOf("generation"));
                assertThat(requests.getLast().toString()).doesNotContain("Pliki.md","KNOWLEDGE BASE").contains("USER_STYLE_KEEP",message);
                assertThat(requests.getLast().path("max_tokens").asInt()).isEqualTo(512);
                history.add(ConversationMessage.chat("incident",context.requestId(),MessageRole.USER,message,Instant.now()));
                history.add(ConversationMessage.chat("incident",context.requestId(),MessageRole.ASSISTANT,result.response(),Instant.now()));
            }
            assertThat(requests).hasSize(3);
        } finally {server.stop(0);}
    }
}

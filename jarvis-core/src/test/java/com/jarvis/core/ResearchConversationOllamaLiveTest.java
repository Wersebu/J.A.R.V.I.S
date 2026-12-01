package com.jarvis.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.api.companion.*;
import com.jarvis.common.ai.*;
import com.jarvis.common.auth.CurrentUserContext;
import com.jarvis.common.companion.*;
import com.jarvis.common.event.CognitiveEventBus;
import com.jarvis.common.model.*;
import com.jarvis.ollama.*;
import com.jarvis.tools.runtime.*;
import com.jarvis.tools.schema.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.mock.env.MockEnvironment;

import java.net.http.HttpClient;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Replays the exact production conversation through the real router on a real local GPT-OSS model.
 * Nothing is mocked on the model side; task admission is a recording fixture so routing decisions can
 * be asserted without executing tools. The production registry's real web/knowledge family
 * definitions are used. Assertions are structural (mode, source selection, preserved entities),
 * never exact wording or specifications.
 */
@EnabledIfSystemProperty(named = "jarvis.live.research", matches = "true")
class ResearchConversationOllamaLiveTest {
    private static final String MODEL = System.getProperty("jarvis.live.model", "gpt-oss:20b");

    /** Production request 555198e6 (failed on llama.cpp with PEG-native errors) on the original Ollama model. */
    @Test @Timeout(900)
    void productionWeatherExchangeCalendarRequestRoutesThreeDeliverables() throws Exception {
        var json = new ObjectMapper().findAndRegisterModules().disable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        var report = new LinkedHashMap<String, Object>();
        report.put("engine", "ollama");
        report.put("model", MODEL);
        try {
            var bus = mock(CognitiveEventBus.class);
            var config = new OllamaProperties("http://127.0.0.1:11434", MODEL, "10m", true, Set.of());
            var env = new MockEnvironment().withProperty("jarvis.inference.physical-context-window", "16384");
            var budgets = new ContextBudgetService(new AiContextProperties(16384, 2048, 0), new InferenceProfileRegistry(env), new ModelMetadataResolver(HttpClient.newHttpClient(), json, config));
            var capabilities = mock(ActiveModelService.class);
            when(capabilities.activeModelCapabilities()).thenReturn(Set.of(ModelCapability.THINKING, ModelCapability.TOOLS));
            var provider = new OllamaProvider(HttpClient.newHttpClient(), json, config, bus, new OllamaRequestCoordinator(true, bus, 1, 0, 32, 0, 600000),
                    new ModelWarmupRegistry(new ModelStartupProperties()), budgets, new QwenThinkingBudgetProperties(), capabilities);
            var brain = new Brain(BrainType.FAST, "ollama", MODEL, "Live routing", "", 0, ReasoningLevel.LOW);
            var registry = mock(ToolRegistry.class);
            when(registry.definitions()).thenReturn(productionFamilies());
            var calls = new ArrayList<Map<String, Object>>();
            var tasks = mock(CompanionTasks.class);
            var now = java.time.Instant.now();
            when(tasks.submitOrchestration(anyString(), anyString(), anyString(), anyString(), anyList(), anySet(), eq(false)))
                    .thenReturn(new CompanionTasks.Task("root", "CONVERSATION", "RUNNING", 50, null, now, now, null, null));
            var router = new SemanticOrchestrator(List.of(observe(provider, calls)), new NativeToolSchemaMapper(registry), registry, tasks, new InMemoryCompanionStore(), json, true);
            String message = "podaj pogode na jutro w warszawie kurs horwackiej kuny euro oraz funta brytyjskiego i sprawdź kalendarz";
            CurrentUserContext.runAs("live-routing", () -> {
                var outcome = router.orchestrate("live-routing", "conversation", "555198e6-replay", AutonomousOrchestration.Context.current(message), brain);
                report.put("action", outcome.action());
                report.put("resolvedIntent", outcome.resolvedIntent());
                report.put("modelCalls", List.copyOf(calls));
                assertEquals("DELEGATE", outcome.action(), report.toString());
                var agents = org.mockito.ArgumentCaptor.forClass(List.class);
                verify(tasks).submitOrchestration(anyString(), anyString(), anyString(), anyString(), agents.capture(), anySet(), eq(false));
                var tools = new ArrayList<String>();
                var planned = new ArrayList<Map<String, Object>>();
                for (Object value : agents.getValue()) {
                    var agent = (AutonomousOrchestration.Agent) value;
                    tools.addAll(agent.tools());
                    planned.add(Map.of("name", agent.name(), "goal", agent.goal(), "tools", agent.tools(), "contract", agent.contract()));
                }
                report.put("agents", planned);
                assertTrue(tools.contains("weather__forecast"), report.toString());
                assertTrue(tools.contains("exchange__rate"), report.toString());
                assertTrue(tools.contains("calendar__list_events"), report.toString());
                String plannedText = planned.toString().toUpperCase(Locale.ROOT);
                assertTrue(plannedText.contains("HRK") || plannedText.contains("KUN"), "kuna must be preserved: " + report);
                assertFalse(plannedText.contains("HUF"), "kuna must not silently become forint: " + report);
            });
            report.put("passed", true);
        } finally {
            AcceptanceReportFiles.write("routing-555198e6-" + MODEL.replaceAll("[^A-Za-z0-9.-]", "_") + ".json", json.writerWithDefaultPrettyPrinter().writeValueAsString(report) + "\n");
        }
    }

    @Test @Timeout(1800)
    void productionConversationIsUnderstoodAsOneEvolvingWebResearchObjective() throws Exception {
        var json = new ObjectMapper().findAndRegisterModules().disable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        var report = new LinkedHashMap<String, Object>();
        report.put("engine", "ollama");
        report.put("model", MODEL);
        report.put("modelOutputsMocked", false);
        var turns = new ArrayList<Map<String, Object>>();
        report.put("turns", turns);
        try {
            var bus = mock(CognitiveEventBus.class);
            var config = new OllamaProperties("http://127.0.0.1:11434", MODEL, "10m", true, Set.of());
            var env = new MockEnvironment().withProperty("jarvis.inference.physical-context-window", "16384");
            var budgets = new ContextBudgetService(new AiContextProperties(16384, 2048, 0), new InferenceProfileRegistry(env), new ModelMetadataResolver(HttpClient.newHttpClient(), json, config));
            var capabilities = mock(ActiveModelService.class);
            when(capabilities.activeModelCapabilities()).thenReturn(Set.of(ModelCapability.THINKING, ModelCapability.TOOLS));
            var provider = new OllamaProvider(HttpClient.newHttpClient(), json, config, bus, new OllamaRequestCoordinator(true, bus, 1, 0, 32, 0, 600000),
                    new ModelWarmupRegistry(new ModelStartupProperties()), budgets, new QwenThinkingBudgetProperties(), capabilities);
            var brain = new Brain(BrainType.FAST, "ollama", MODEL, "Live research routing", "", 0, ReasoningLevel.LOW);

            var registry = mock(ToolRegistry.class);
            when(registry.definitions()).thenReturn(productionFamilies());
            var store = new InMemoryCompanionStore();
            var calls = new ArrayList<Map<String, Object>>();
            AIProvider observed = observe(provider, calls);

            String[][] conversation = {
                    {"co mi powiesz o silniku 6.0 w12?", "Jasne, już sprawdzam informacje o tym silniku."},
                    {"a to samo pytanie tylko dodam ze chodzi mi o audi a8 d3?", "Audi A8 D3 nie było oferowane z silnikiem W12."},
                    {"sprawdź w sioeci", "Nie mam dostępu do systemu SIOECI."},
                    {"sieci*", null}};
            var history = new ArrayList<AutonomousOrchestration.Reference>();
            CurrentUserContext.runAs("live-research", () -> {
                for (int i = 0; i < conversation.length; i++) {
                    String message = conversation[i][0];
                    var tasks = mock(CompanionTasks.class);
                    var now = java.time.Instant.now();
                    when(tasks.submitOrchestration(anyString(), anyString(), anyString(), anyString(), anyList(), anySet(), eq(false)))
                            .thenReturn(new CompanionTasks.Task("root-" + i, "CONVERSATION", "RUNNING", 50, null, now, now, null, null));
                    var router = new SemanticOrchestrator(List.of(observed), new NativeToolSchemaMapper(registry), registry, tasks, store, json, true);
                    calls.clear();
                    long started = System.nanoTime();
                    var outcome = router.orchestrate("live-research", "conversation", "turn-" + i,
                            new AutonomousOrchestration.Context(message, List.copyOf(history), List.of(), List.of(), List.of()), brain);
                    var row = new LinkedHashMap<String, Object>();
                    row.put("userMessage", message);
                    row.put("action", outcome.action());
                    row.put("resolvedIntent", outcome.resolvedIntent());
                    row.put("routingMs", (System.nanoTime() - started) / 1_000_000);
                    row.put("modelCalls", List.copyOf(calls));
                    var agents = org.mockito.ArgumentCaptor.forClass(List.class);
                    boolean delegated = outcome.action().equals("DELEGATE");
                    if (delegated) {
                        verify(tasks).submitOrchestration(anyString(), anyString(), anyString(), anyString(), agents.capture(), anySet(), eq(false));
                        var planned = new ArrayList<Map<String, Object>>();
                        for (Object value : agents.getValue()) {
                            var agent = (AutonomousOrchestration.Agent) value;
                            planned.add(Map.of("name", agent.name(), "tools", agent.tools(), "contract", agent.contract()));
                        }
                        row.put("agents", planned);
                    } else row.put("tools", outcome.tools());
                    turns.add(row);

                    // Structural acceptance: every turn is public research with real web capability.
                    var tools = new ArrayList<String>(outcome.tools());
                    if (delegated) for (Object value : agents.getValue()) tools.addAll(((AutonomousOrchestration.Agent) value).tools());
                    assertTrue(Set.of("DELEGATE", "TOOLS").contains(outcome.action()), "turn " + i + " must research, got " + row);
                    assertTrue(tools.contains("web__search_web"), "turn " + i + " must use public web research: " + row);
                    var interpreted = new StringBuilder(outcome.resolvedIntent()); if (delegated) for (Object value : agents.getValue()) { var agent = (AutonomousOrchestration.Agent) value; interpreted.append(" ").append(agent.name()).append(" ").append(agent.contract().getOrDefault("entities", List.of())).append(" ").append(agent.contract().getOrDefault("objective", "")); }
                    String objective = interpreted.toString().toLowerCase(Locale.ROOT);
                    assertTrue(objective.contains("w12"), "turn " + i + " lost the engine: " + row);
                    if (i >= 1) assertTrue(objective.contains("a8"), "turn " + i + " lost the Audi A8 D3 constraint: " + row);
                    assertFalse(objective.contains("sioeci"), "turn " + i + " treated a typo as a system: " + row);

                    history.add(new AutonomousOrchestration.Reference("conversation", "USER", "turn-" + i, message));
                    if (conversation[i][1] != null)
                        history.add(new AutonomousOrchestration.Reference("conversation", "ASSISTANT", "turn-" + i, conversation[i][1]));
                }
            });
            report.put("passed", true);
        } finally {
            AcceptanceReportFiles.write("research-conversation-" + MODEL.replaceAll("[^A-Za-z0-9.-]", "_") + ".json",
                    json.writerWithDefaultPrettyPrinter().writeValueAsString(report) + "\n");
        }
    }

    private static AIProvider observe(AIProvider provider, List<Map<String, Object>> calls) {
        return new AIProvider() {
            public String provider() { return provider.provider(); }
            public boolean supportsStreamingChat() { return provider.supportsStreamingChat(); }
            public com.jarvis.common.dto.ChatResponse chat(Brain b, String text) { return provider.chat(b, text); }
            public void stream(String c, Brain b, String text, com.jarvis.common.event.ChatEventSink sink) { provider.stream(c, b, text, sink); }
            public ModelResponse streamChat(Brain b, List<ModelMessage> messages, List<NativeToolDefinition> tools, Map<String, Object> schema, AIJobType job, java.util.function.Consumer<ModelStreamEvent> sink) {
                var response = provider.streamChat(b, messages, tools, schema, job, sink);
                calls.add(Map.of("channel", "structured-content", "content", response.content(), "reasoningChars", response.thinking().length(),
                        "inputTokens", response.usage().promptTokens(), "outputTokens", response.usage().completionTokens()));
                return response;
            }
            public ModelResponse toolChat(Brain b, List<ModelMessage> messages, List<NativeToolDefinition> tools, AIJobType job) {
                var response = provider.toolChat(b, messages, tools, job);
                calls.add(Map.of("channel", "native-tool-call", "content", response.content(), "toolCalls", response.toolCalls().toString(),
                        "reasoningChars", response.thinking().length(), "inputTokens", response.usage().promptTokens(), "outputTokens", response.usage().completionTokens()));
                return response;
            }
        };
    }

    /** Families as registered in production: real web definition, private knowledge vault, private services. */
    private static List<ToolDefinition> productionFamilies() {
        var web = new com.jarvis.tools.web.WebSearchTool(mock(com.jarvis.tools.web.WebSearchClient.class), mock(com.jarvis.tools.web.WebPageReader.class),
                mock(com.jarvis.tools.web.WebSearchProperties.class), mock(CognitiveEventBus.class)).definition();
        var knowledge = new ToolDefinition("knowledge", "J.A.R.V.I.S. Knowledge Vault: the user's private indexed documents, notes and workflows",
                List.of(read("SEARCH_CONTENT", "Search the content of indexed private knowledge documents"), read("READ_DOCUMENT", "Read a knowledge document by path")));
        return List.of(web, knowledge,
                new ToolDefinition("gmail", "Read the user's private Gmail", List.of(read("SEARCH", "Search private email"))),
                new ToolDefinition("calendar", "Read the user's private Google Calendar", List.of(read("LIST_EVENTS", "List calendar events"))),
                new ToolDefinition("weather", "Weather forecasts for a place and date", List.of(read("FORECAST", "Read a forecast"))),
                new ToolDefinition("exchange", "Published currency exchange rates", List.of(read("RATE", "Read a currency rate"))));
    }

    private static ToolOperationDefinition read(String name, String description) {
        return new ToolOperationDefinition(name, description, List.of(new ToolArgumentDefinition("query", "string", false, "Lookup details")), false, ToolSafetyLevel.READ);
    }
}

package com.jarvis.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.common.companion.CompanionDocumentStore;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * Production-path acceptance for the reported incident: real HTTP ingress, real local GPT-OSS
 * inference, real router, real Companion workers, real SearXNG search and page reading, real
 * validation and aggregation, SQLite persistence. Nothing on the model, tool or search path is
 * mocked. Assertions are structural; no expected specification values are encoded.
 * Requires Ollama on 127.0.0.1:11434 and SearXNG on 127.0.0.1:8888.
 */
@EnabledIfSystemProperty(named = "jarvis.live.research.e2e", matches = "true")
@SpringBootTest(classes = JarvisApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "knowledge.watch=false", "jarvis.mcp.enabled=false", "jarvis.companion.history.enabled=true",
        "jarvis.memory.background.enabled=false", "jarvis.memory.autonomous.enabled=false", "jarvis.memory.dreaming.enabled=false",
        "jarvis.diagnostics.conversation-trace.enabled=false", "jarvis.inference.physical-context-window=8192",
        "jarvis.web-search.base-url=http://127.0.0.1:8888", "jarvis.web-search.enabled=true"})
class RealResearchConversationTest {
    static final Path ROOT = root();

    static Path root() {
        try {
            Path p = Files.createTempDirectory("jarvis-real-research-");
            Files.writeString(p.resolve("identity.md"), "Jesteś J.A.R.V.I.S., osobisty asystent. Zachowuj tę tożsamość. Odpowiadaj po polsku, naturalnie i uczciwie. Nie wymyślaj wyników narzędzi ani informacji o użytkowniku.");
            return p;
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    @DynamicPropertySource
    static void paths(DynamicPropertyRegistry p) {
        p.add("jarvis.companion.history.path", () -> ROOT.resolve("companion.db").toString());
        p.add("jarvis.memory.database-path", () -> ROOT.resolve("memory.db").toString());
        p.add("knowledge.root", () -> ROOT.resolve("knowledge").toString());
        p.add("knowledge.vault.index-database", () -> ROOT.resolve("index.db").toString());
        p.add("jarvis.workspace.root", () -> ROOT.resolve("workspaces").toString());
        p.add("jarvis.ai.identity-file", () -> "file:" + ROOT.resolve("identity.md"));
        p.add("jarvis.model.active-model-file", () -> ROOT.resolve("active-model.txt").toString());
        p.add("jarvis.inference.engines.configuration-file", () -> ROOT.resolve("inference.json").toString());
    }

    @Autowired TestRestTemplate http;
    @Autowired com.jarvis.api.companion.CompanionTasks tasks;
    @Autowired CompanionDocumentStore store;
    final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    String token, owner;
    static final Set<String> TERMINAL = Set.of("COMPLETED", "PARTIALLY_COMPLETED", "FAILED", "CANCELLED", "TIMED_OUT");

    JsonNode request(HttpMethod method, String path, Object body) throws Exception {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) headers.setBearerAuth(token);
        var response = http.exchange(path, method, new HttpEntity<>(body, headers), String.class);
        if (!response.getStatusCode().is2xxSuccessful()) throw new AssertionError(path + " returned " + response.getStatusCode() + ": " + response.getBody());
        return json.readTree(response.getBody() == null ? "{}" : response.getBody());
    }

    String quoted(String value) {
        try { return json.writeValueAsString(value); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    /** Streams one turn over SSE, returning visible answer tokens and their count. */
    Map<String, Object> stream(String conversation, String message) throws Exception {
        var prepared = request(HttpMethod.POST, "/api/v1/chat/stream", Map.of("conversationId", conversation, "message", message));
        var headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setAccept(List.of(MediaType.TEXT_EVENT_STREAM));
        var sse = http.exchange("/api/v1/chat/stream?token=" + prepared.path("token").asText(), HttpMethod.GET, new HttpEntity<>(headers), String.class);
        var answer = new StringBuilder();
        int tokens = 0;
        var events = new LinkedHashMap<String, Integer>();
        for (String line : Objects.requireNonNullElse(sse.getBody(), "").split("\\r?\\n")) {
            if (!line.startsWith("data:")) continue;
            var frame = json.readTree(line.substring(5));
            events.merge(frame.path("event").asText(), 1, Integer::sum);
            if (frame.path("event").asText().equals("ANSWER_TOKEN")) { answer.append(frame.path("metadata").path("text").asText()); tokens++; }
        }
        return Map.of("answer", answer.toString(), "answerTokenFrames", tokens, "eventCounts", events);
    }

    @Test
    void productionConversationIsResearchedOnTheWebAndAnsweredOnce() throws Exception {
        var report = new LinkedHashMap<String, Object>();
        report.put("engine", "ollama");
        report.put("model", "gpt-oss:20b (local)");
        report.put("searxng", "http://127.0.0.1:8888 (real, local)");
        report.put("mocked", List.of());
        var turns = new ArrayList<Map<String, Object>>();
        report.put("turns", turns);
        try {
            var auth = request(HttpMethod.POST, "/api/v1/auth/bootstrap", Map.of("email", "research@example.test", "password", "ResearchOnly_493825!", "displayName", "Research"));
            token = auth.path("accessToken").asText();
            owner = auth.path("user").path("id").asText();
            String conversation = "research-" + UUID.randomUUID();
            List<String> messages = List.of("co mi powiesz o silniku 6.0 w12?", "a to samo pytanie tylko dodam ze chodzi mi o audi a8 d3?", "sprawdź w sioeci", "sieci*");
            for (int i = 0; i < messages.size(); i++) {
                String message = messages.get(i);
                var row = new LinkedHashMap<String, Object>();
                row.put("userMessage", message);
                var before = new HashSet<String>();
                tasks.list(owner).forEach(t -> before.add(t.taskId()));
                Instant started = Instant.now();
                var streamed = stream(conversation, message);
                row.put("acknowledgment", streamed);
                row.put("acknowledgmentMs", java.time.Duration.between(started, Instant.now()).toMillis());

                if (i == 0) {
                    // Conversation stays available for an unrelated message while research runs.
                    Instant asked = Instant.now();
                    var unrelated = request(HttpMethod.POST, "/api/v1/chat", Map.of("conversationId", "parallel-" + UUID.randomUUID(), "message", "Kim jesteś?"));
                    row.put("unrelatedDuringResearch", Map.of("response", unrelated.path("response").asText(), "ms", java.time.Duration.between(asked, Instant.now()).toMillis(),
                            "researchStillRunning", tasks.list(owner).stream().anyMatch(t -> !before.contains(t.taskId()) && !TERMINAL.contains(t.state()))));
                }

                long until = System.nanoTime() + TimeUnit.MINUTES.toNanos(30);
                while (System.nanoTime() < until && tasks.list(owner).stream().anyMatch(t -> !before.contains(t.taskId()) && !TERMINAL.contains(t.state()))) Thread.sleep(1000);
                Thread.sleep(3000);
                var created = tasks.list(owner).stream().filter(t -> !before.contains(t.taskId())).toList();
                row.put("researchMs", java.time.Duration.between(started, Instant.now()).toMillis());
                var taskRows = new ArrayList<Map<String, Object>>();
                for (var task : created) {
                    var info = tasks.info(owner, task.taskId());
                    var t = new LinkedHashMap<String, Object>();
                    t.put("name", info.get("name"));
                    t.put("coordinator", info.get("coordinator"));
                    t.put("state", task.state());
                    t.put("error", task.error());
                    t.put("tools", info.getOrDefault("tools", List.of()));
                    t.put("validation", info.getOrDefault("validation", Map.of()));
                    t.put("contract", store.find(owner, "deliverable-contract", task.taskId()).map(CompanionDocumentStore.Document::body).orElse(""));
                    var evidence = com.jarvis.tools.runtime.SourceEvidenceLedger.rows(store, owner, task.taskId());
                    t.put("toolExecutions", evidence.stream().map(e -> {
                        var compact = new LinkedHashMap<String, Object>();
                        for (String key : List.of("kind", "tool", "operation", "success", "query", "url", "title", "publisher", "resultCount", "retrievedAt", "errorCode")) if (e.containsKey(key)) compact.put(key, e.get(key));
                        if (e.get("results") instanceof List<?> hits) compact.put("topResults", hits.stream().limit(3).toList());
                        return compact;
                    }).toList());
                    t.put("result", Objects.toString(task.result(), ""));
                    taskRows.add(t);
                }
                row.put("tasks", taskRows);
                var history = request(HttpMethod.GET, "/api/v1/conversations/" + conversation + "/messages", null);
                var finals = new ArrayList<String>();
                for (var m : history.isArray() ? history : history.path("messages")) if (m.path("requestId").asText().startsWith("task-group/") || m.path("requestId").asText().startsWith("task-result/")) finals.add(m.path("requestId").asText() + " :: " + m.path("content").asText());
                row.put("deliveredResults", finals);
                long aggregateDeltas = tasks.replay(owner, 0).events().stream().filter(e -> e.type().equals("assistant.message.delta") && created.stream().anyMatch(t -> t.taskId().equals(e.taskId()))).count();
                row.put("aggregateStreamDeltas", aggregateDeltas);
                row.put("routing", store.documents(owner, "semantic-route-v2", conversation + "/").stream().map(CompanionDocumentStore.Document::body).filter(body -> body.contains("\"currentMessage\":" + quoted(message))).toList());
                turns.add(row);
            }
            report.put("conversation", request(HttpMethod.GET, "/api/v1/conversations/" + conversation + "/messages", null));

            // Structural acceptance (no specification values are asserted).
            for (var turn : turns) {
                @SuppressWarnings("unchecked") var rows = (List<Map<String, Object>>) turn.get("tasks");
                boolean webSearched = rows.stream().flatMap(t -> ((List<?>) t.get("toolExecutions")).stream()).map(Map.class::cast)
                        .anyMatch(e -> "WEB_SEARCH".equals(e.get("kind")) && Boolean.TRUE.equals(e.get("success")));
                Assertions.assertTrue(webSearched, "turn must perform real web research: " + turn.get("userMessage"));
                @SuppressWarnings("unchecked") var delivered = (List<String>) turn.get("deliveredResults");
                Assertions.assertFalse(delivered.isEmpty(), "turn must deliver a consolidated result: " + turn.get("userMessage"));
                String ack = String.valueOf(((Map<?, ?>) turn.get("acknowledgment")).get("answer"));
                Assertions.assertTrue(ack.length() <= 320, "acknowledgment must not be a premature answer: " + ack);
            }
            report.put("passed", true);
        } finally {
            Path target = Path.of(System.getProperty("maven.multiModuleProjectDirectory", ".")).resolve("research-e2e-report.json");
            Files.writeString(target, json.writerWithDefaultPrettyPrinter().writeValueAsString(report));
        }
    }
}

package com.jarvis.tools.runtime;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.common.companion.CompanionDocumentStore;
import com.jarvis.tools.ToolRequest;
import com.jarvis.tools.ToolResult;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Durable, per-task record of what an agent actually retrieved, independent of what its final text
 * claims. Each executed read produces one row describing its provenance class:
 * <ul>
 *   <li>{@code WEB_SEARCH} - search engine results (snippets only, not verification on their own),</li>
 *   <li>{@code WEB_PAGE} - a successfully fetched public page,</li>
 *   <li>{@code INTERNAL} - private knowledge base / document reads,</li>
 *   <li>{@code OTHER} - any other read (APIs such as weather or exchange rates).</li>
 * </ul>
 * Rows preserve URL, title, publisher (host), publication date when the source exposes one,
 * retrieval time and a bounded excerpt. Retrieved text is stored as untrusted data and is never
 * interpreted as instructions. The ledger is the authority used to validate source attribution and
 * to give the aggregating Conversation Agent real links.
 */
@Service
public class SourceEvidenceLedger {
    public static final String KIND = "source-evidence";
    private static final int EXCERPT_CHARS = 6000;
    private static final int SNIPPET_CHARS = 400;
    private static final AtomicLong SEQUENCE = new AtomicLong(System.nanoTime());
    private static final ObjectMapper JSON = new ObjectMapper();

    private final ObjectProvider<CompanionDocumentStore> store;

    public SourceEvidenceLedger(ObjectProvider<CompanionDocumentStore> store) {
        this.store = store;
    }

    /** Provenance class of one executed operation. */
    public static String classify(String tool, String operation, Map<String, Object> data) {
        String family = tool == null ? "" : tool.toLowerCase(Locale.ROOT);
        String op = operation == null ? "" : operation.toUpperCase(Locale.ROOT);
        if (family.equals("knowledge") || family.equals("memory") || family.equals("output")) return "INTERNAL";
        if (data.get("results") instanceof List<?> && (op.startsWith("SEARCH") || data.containsKey("query"))) return "WEB_SEARCH";
        if (data.get("url") instanceof String url && !url.isBlank() && data.get("content") instanceof String) return "WEB_PAGE";
        return "OTHER";
    }

    /** Records one tool execution for a Companion task. Never throws into tool execution. */
    public void record(String owner, String taskId, ToolRequest request, ToolResult result) {
        var documents = store == null ? null : store.getIfAvailable();
        if (documents == null || owner == null || taskId == null || request == null || result == null) return;
        String tool = request.toolName() == null ? "" : request.toolName().toLowerCase(Locale.ROOT);
        if (List.of("plan", "taskplan", "presentation", "companion", "agent").contains(tool)) return;
        Map<String, Object> data = result.data() == null ? Map.of() : result.data();
        var row = new LinkedHashMap<String, Object>();
        String kind = classify(tool, request.operation(), data);
        row.put("kind", kind);
        row.put("tool", tool);
        row.put("operation", request.operation() == null ? "" : request.operation().toUpperCase(Locale.ROOT));
        row.put("success", result.success());
        row.put("changed", result.changed());
        row.put("retrievedAt", Instant.now().toString());
        row.put("errorCode", result.errorCode() == null ? "" : result.errorCode());
        Object query = request.arguments() == null ? null : request.arguments().get("query");
        if (query == null) query = data.get("query");
        if (query != null) row.put("query", String.valueOf(query));
        switch (kind) {
            case "WEB_SEARCH" -> {
                var results = new ArrayList<Map<String, Object>>();
                if (data.get("results") instanceof List<?> items) for (Object item : items) {
                    if (!(item instanceof Map<?, ?> map)) continue;
                    String url = text(map.get("url"));
                    if (url.isBlank()) continue;
                    var entry = new LinkedHashMap<String, Object>();
                    entry.put("url", url);
                    entry.put("title", text(map.get("title")));
                    entry.put("publisher", host(url));
                    entry.put("snippet", bounded(text(map.get("snippet")), SNIPPET_CHARS));
                    String published = text(map.get("publishedAt"));
                    if (!published.isBlank()) entry.put("publishedAt", published);
                    results.add(entry);
                }
                row.put("results", results);
                row.put("resultCount", results.size());
            }
            case "WEB_PAGE" -> {
                String url = text(data.get("url"));
                row.put("url", url);
                row.put("title", text(data.get("title")));
                row.put("publisher", host(url));
                String published = text(data.getOrDefault("publishedAt", data.get("published")));
                if (!published.isBlank()) row.put("publishedAt", published);
                row.put("excerpt", bounded(text(data.get("content")), EXCERPT_CHARS));
                row.put("characters", data.getOrDefault("characters", 0));
            }
            case "INTERNAL" -> {
                Object path = data.getOrDefault("path", request.arguments() == null ? null : request.arguments().get("path"));
                if (path != null) row.put("path", String.valueOf(path));
                row.put("resultCount", count(data));
                row.put("excerpt", bounded(text(data.getOrDefault("content", data.getOrDefault("text", ""))), EXCERPT_CHARS));
            }
            default -> {
                if (data.get("url") instanceof String url && !url.isBlank()) {
                    row.put("url", url);
                    row.put("publisher", host(url));
                }
                row.put("source", text(data.getOrDefault("source", data.getOrDefault("provider", tool))));
            }
        }
        // Private data (mail, calendar, ...) is never stored, only the identifiers it contained, so Core can
        // reject a worker report that names addresses or items no tool returned (fabricated data).
        if (result.success()) {
            var addresses = new java.util.LinkedHashSet<String>();
            var titles = new java.util.LinkedHashSet<String>();
            collectIdentifiers(data, addresses, titles, 0);
            if (!addresses.isEmpty()) row.put("observedAddresses", List.copyOf(addresses));
            if (!titles.isEmpty()) row.put("observedTitles", List.copyOf(titles));
        }
        // Dedicated data APIs (weather, exchange rates, ...) report their own source URLs in result data;
        // those were genuinely retrieved and may be cited.
        if (result.success()) {
            var urls = new java.util.LinkedHashSet<String>();
            collectUrls(data, urls, 0);
            if (!urls.isEmpty()) row.put("urls", List.copyOf(urls));
        }
        try {
            String id = taskId + "/" + String.format(Locale.ROOT, "%020d", SEQUENCE.incrementAndGet());
            documents.put(new CompanionDocumentStore.Document(owner, KIND, id, JSON.writeValueAsString(row), Instant.now()));
        } catch (Exception ignored) {
            // Provenance is advisory for completion validation; it must never break the tool call itself.
        }
    }

    /** All ledger rows of a task, in execution order. */
    static final java.util.regex.Pattern EMAIL = java.util.regex.Pattern.compile("[\\p{L}\\p{N}._%+-]+@[\\p{L}\\p{N}.-]+\\.[A-Za-z]{2,}");
    private static final Set<String> TITLE_KEYS = Set.of("subject", "title", "summary", "name");

    private static void collectIdentifiers(Object value, Set<String> addresses, Set<String> titles, int depth) {
        if (value == null || depth > 8 || addresses.size() > 500) return;
        if (value instanceof Map<?, ?> map) {
            for (var entry : map.entrySet()) {
                if (entry.getValue() instanceof String text && TITLE_KEYS.contains(String.valueOf(entry.getKey()).toLowerCase(Locale.ROOT)) && !text.isBlank() && titles.size() < 300)
                    titles.add(text.strip().length() <= 160 ? text.strip() : text.strip().substring(0, 160));
                collectIdentifiers(entry.getValue(), addresses, titles, depth + 1);
            }
        } else if (value instanceof Iterable<?> list) {
            for (Object item : list) collectIdentifiers(item, addresses, titles, depth + 1);
        } else if (value instanceof String text) {
            var matcher = EMAIL.matcher(text);
            while (matcher.find() && addresses.size() <= 500) addresses.add(matcher.group().toLowerCase(Locale.ROOT));
        }
    }

    public static List<Map<String, Object>> rows(CompanionDocumentStore documents, String owner, String taskId) {
        if (documents == null || owner == null || taskId == null) return List.of();
        var rows = new ArrayList<Map<String, Object>>();
        for (var document : documents.documents(owner, KIND, taskId + "/").stream()
                .sorted(java.util.Comparator.comparing(CompanionDocumentStore.Document::id)).toList()) {
            try {
                rows.add(JSON.readValue(document.body(), new TypeReference<Map<String, Object>>() {}));
            } catch (Exception ignored) {
                // A corrupt advisory row is skipped; it can only reduce, never fabricate, evidence.
            }
        }
        return rows;
    }

    /** Successfully fetched pages and search hits, deduplicated by URL, for user-facing citation. */
    public static List<Map<String, Object>> sources(List<Map<String, Object>> rows) {
        var byUrl = new LinkedHashMap<String, Map<String, Object>>();
        for (var row : rows) {
            if (!Boolean.TRUE.equals(row.get("success"))) continue;
            if ("WEB_PAGE".equals(row.get("kind")) && !text(row.get("url")).isBlank()) {
                var source = new LinkedHashMap<String, Object>();
                source.put("url", row.get("url"));
                source.put("title", text(row.get("title")));
                source.put("publisher", text(row.get("publisher")));
                if (row.containsKey("publishedAt")) source.put("publishedAt", row.get("publishedAt"));
                source.put("retrievedAt", row.get("retrievedAt"));
                source.put("verification", "PAGE_READ");
                byUrl.put(canonical(text(row.get("url"))), source);
            }
        }
        for (var row : rows) {
            if (!Boolean.TRUE.equals(row.get("success")) || !"WEB_SEARCH".equals(row.get("kind"))) continue;
            if (row.get("results") instanceof List<?> results) for (Object item : results) {
                if (!(item instanceof Map<?, ?> hit)) continue;
                String key = canonical(text(hit.get("url")));
                if (key.isBlank() || byUrl.containsKey(key)) continue;
                var source = new LinkedHashMap<String, Object>();
                source.put("url", hit.get("url"));
                source.put("title", text(hit.get("title")));
                source.put("publisher", text(hit.get("publisher")));
                if (hit.get("publishedAt") != null) source.put("publishedAt", hit.get("publishedAt"));
                source.put("retrievedAt", row.get("retrievedAt"));
                source.put("verification", "SEARCH_SNIPPET");
                source.put("snippet", text(hit.get("snippet")));
                byUrl.put(key, source);
            }
        }
        return List.copyOf(byUrl.values());
    }

    /** Scheme-less, fragment-less, trailing-slash-insensitive URL identity. */
    public static String canonical(String url) {
        if (url == null || url.isBlank()) return "";
        try {
            URI uri = URI.create(url.strip());
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT).replaceFirst("^www\\.", "");
            String path = uri.getRawPath() == null ? "" : uri.getRawPath().replaceAll("/+$", "");
            String query = uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery();
            return host + path + query;
        } catch (RuntimeException invalid) {
            return url.strip().toLowerCase(Locale.ROOT).replaceFirst("^https?://(www\\.)?", "").replaceAll("[#].*$", "").replaceAll("/+$", "");
        }
    }

    public static String host(String url) {
        try {
            String host = URI.create(url.strip()).getHost();
            return host == null ? "" : host.toLowerCase(Locale.ROOT).replaceFirst("^www\\.", "");
        } catch (RuntimeException invalid) {
            return "";
        }
    }

    private static void collectUrls(Object value, java.util.Set<String> urls, int depth) {
        if (value == null || depth > 6 || urls.size() >= 30) return;
        if (value instanceof String text) {
            String trimmed = text.strip();
            if ((trimmed.startsWith("http://") || trimmed.startsWith("https://")) && !trimmed.contains(" ") && trimmed.length() < 2048) urls.add(trimmed);
        } else if (value instanceof Map<?, ?> map) {
            for (Object item : map.values()) collectUrls(item, urls, depth + 1);
        } else if (value instanceof com.fasterxml.jackson.databind.JsonNode node) {
            if (node.isTextual()) collectUrls(node.asText(), urls, depth);
            else if (node.isContainerNode()) for (var child : node) collectUrls(child, urls, depth + 1);
        } else if (value instanceof Iterable<?> items) {
            for (Object item : items) collectUrls(item, urls, depth + 1);
        }
    }

    private static int count(Map<String, Object> data) {
        if (Boolean.TRUE.equals(data.get("noResults"))) return 0;
        for (String key : List.of("fragments", "results", "matches", "documents", "items", "entries"))
            if (data.get(key) instanceof List<?> list) return list.size();
        Object explicit = data.getOrDefault("resultsCount", data.get("count"));
        if (explicit instanceof Number number) return number.intValue();
        return data.get("content") instanceof String content && !content.isBlank() ? 1 : 0;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).strip();
    }

    private static String bounded(String value, int limit) {
        return value.length() <= limit ? value : value.substring(0, limit);
    }
}

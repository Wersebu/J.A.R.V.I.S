package com.jarvis.api.companion;

import com.jarvis.tools.runtime.SourceEvidenceLedger;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Separates "the agent stopped" from "the agent delivered what was asked".
 *
 * <p>Validation is proportional: it applies to deliverables whose contract declares public or mixed
 * sources (factual research). Private-data retrievals keep their existing completion semantics.
 * Checks are structural and subject-independent:</p>
 * <ul>
 *   <li>actual external retrieval happened when public research was possible,</li>
 *   <li>the required entities appear in the deliverable and in the retrieved evidence (so research
 *       about one engine or model cannot silently become research about another),</li>
 *   <li>every URL cited by the deliverable was actually returned by a tool in this task,</li>
 *   <li>snippet-only evidence is reported as unverified rather than verified.</li>
 * </ul>
 */
final class DeliverableValidator {
    private DeliverableValidator() {}

    enum Status {
        /** Supported by retrieved pages. */
        VALIDATED,
        /** Accepted, but only partially verified (for example search snippets only). */
        UNVERIFIED,
        /** No usable external evidence for a public-information deliverable. */
        INSUFFICIENT_EVIDENCE,
        /** The deliverable or its evidence is not about the requested entity. */
        ENTITY_MISMATCH,
        /** The deliverable cites sources that were never retrieved. */
        UNSUPPORTED_SOURCE,
        /** Validation does not apply (private data, legacy plans). */
        NOT_APPLICABLE
    }

    record Result(Status status, List<String> reasons, String guidance, int evidenceRows) {
        boolean acceptable() { return status == Status.VALIDATED || status == Status.UNVERIFIED || status == Status.NOT_APPLICABLE; }
        Map<String, Object> wire() { return Map.of("status", status.name(), "reasons", reasons, "evidenceRows", evidenceRows); }
    }

    private static final Pattern URL = Pattern.compile("https?://[^\\s)\\]>\"'`]+");

    /**
     * Research deliverable: public/mixed sources that the router marked as requiring investigation.
     * Plain lookups (weather, a published rate) are not research even when they name entities; giving
     * them the research protocol pushed workers from dedicated APIs into repeated web searches.
     */
    static boolean research(Map<String, Object> contract) {
        return applies(contract) && Boolean.TRUE.equals(contract.get("requiresResearch"));
    }

    static boolean applies(Map<String, Object> contract) {
        if (contract == null || contract.isEmpty()) return false;
        String sources = String.valueOf(contract.getOrDefault("sources", "PRIVATE"));
        return sources.equals("PUBLIC") || sources.equals("MIXED");
    }

    static Result validate(Map<String, Object> contract, Set<String> tools, String deliverable, List<Map<String, Object>> rows) {
        if (!applies(contract)) return new Result(Status.NOT_APPLICABLE, List.of(), "", rows.size());
        String text = deliverable == null ? "" : deliverable;
        boolean webAvailable = tools.stream().anyMatch(t -> t.startsWith("web__search"));
        boolean pageAvailable = tools.stream().anyMatch(t -> t.startsWith("web__read"));
        var reasons = new ArrayList<String>();

        // 1. Every cited URL must have been returned by a tool in this task.
        var known = new LinkedHashSet<String>();
        var knownHosts = new LinkedHashSet<String>();
        for (var row : rows) {
            if (!Boolean.TRUE.equals(row.get("success"))) continue;
            addUrl(known, knownHosts, row.get("url"));
            if (row.get("urls") instanceof List<?> urls) for (Object url : urls) addUrl(known, knownHosts, url);
            if (row.get("results") instanceof List<?> results) for (Object hit : results)
                if (hit instanceof Map<?, ?> map) addUrl(known, knownHosts, map.get("url"));
        }
        var unsupported = new ArrayList<String>();
        var matcher = URL.matcher(text);
        while (matcher.find()) {
            String cited = matcher.group().replaceAll("[.,;:!?]+$", "");
            String canonical = SourceEvidenceLedger.canonical(cited);
            String host = SourceEvidenceLedger.host(cited);
            boolean pathless = canonical.equals(host);
            // A cited site root is supported when that site, or one of its subdomains, was retrieved
            // (e.g. open-meteo.com for data fetched from api.open-meteo.com).
            boolean siteRetrieved = !host.isBlank() && knownHosts.stream().anyMatch(h -> h.equals(host) || h.endsWith("." + host));
            if (!known.contains(canonical) && !(pathless && siteRetrieved)) unsupported.add(cited);
        }
        if (!unsupported.isEmpty()) {
            reasons.add("cited sources were not retrieved in this task: " + String.join(", ", unsupported));
            return new Result(Status.UNSUPPORTED_SOURCE, reasons,
                    "Your deliverable cites URLs that no tool returned in this task: " + String.join(", ", unsupported)
                            + ". Cite only URLs you actually retrieved, or retrieve those pages first. Do not claim sources you did not read.",
                    rows.size());
        }

        // 2. The deliverable must be about the requested entity.
        var salient = salientTokens(contract.get("entities"));
        var deliverableTokens = tokens(text);
        var missing = missing(salient, deliverableTokens);
        if (!missing.isEmpty()) {
            reasons.add("deliverable does not address required subject terms: " + missing);
            return new Result(Status.ENTITY_MISMATCH, reasons,
                    "Your deliverable does not address the required subject (" + String.join(", ", entityList(contract))
                            + "). Missing: " + String.join(", ", missing)
                            + ". Research exactly this subject; do not substitute a similar entity. If it truly cannot be found, say so explicitly.",
                    rows.size());
        }

        if (!webAvailable) return new Result(Status.UNVERIFIED, List.of("public research capability unavailable"), "", rows.size());

        // 3. Public research must rest on actual retrieval that concerns the requested entity.
        var evidenceText = new StringBuilder();
        boolean searched = false, pageRead = false, api = false;
        for (var row : rows) {
            if (!Boolean.TRUE.equals(row.get("success"))) continue;
            String kind = String.valueOf(row.get("kind"));
            if (kind.equals("OTHER")) api = true; // dedicated data API (weather, exchange rates, ...)
            if (kind.equals("WEB_SEARCH") && row.get("results") instanceof List<?> results && !results.isEmpty()) {
                searched = true;
                for (Object hit : results) if (hit instanceof Map<?, ?> map)
                    evidenceText.append(' ').append(map.get("title")).append(' ').append(map.get("snippet")).append(' ').append(map.get("url"));
            } else if (kind.equals("WEB_PAGE")) {
                pageRead = true;
                evidenceText.append(' ').append(row.get("title")).append(' ').append(row.get("excerpt")).append(' ').append(row.get("url"));
            }
        }
        if (!searched && !pageRead && api) return new Result(Status.VALIDATED, List.of("dedicated data API"), "", rows.size());
        if (!searched && !pageRead) {
            reasons.add("no successful public retrieval");
            return new Result(Status.INSUFFICIENT_EVIDENCE, reasons,
                    "No public source has been retrieved yet. Search the web for the exact subject, refine the query (alternative names, designations, another language) when results are empty or off-topic, and read the most relevant pages before answering.",
                    rows.size());
        }
        var evidenceTokens = tokens(evidenceText.toString());
        var ungrounded = missing(salient, evidenceTokens);
        if (!ungrounded.isEmpty()) {
            reasons.add("retrieved sources do not mention: " + ungrounded);
            return new Result(Status.INSUFFICIENT_EVIDENCE, reasons,
                    "The sources retrieved so far do not mention " + String.join(", ", ungrounded)
                            + ", so they do not support a deliverable about " + String.join(", ", entityList(contract))
                            + ". Refine the search to find sources about exactly this subject before answering.",
                    rows.size());
        }
        if (!pageRead && pageAvailable) {
            reasons.add("only search snippets were retrieved");
            return new Result(Status.UNVERIFIED, reasons,
                    "Only search snippets support this deliverable. Open the most relevant source pages and verify the key facts before answering.",
                    rows.size());
        }
        return new Result(Status.VALIDATED, List.of(), "", rows.size());
    }

    private static List<String> entityList(Map<String, Object> contract) {
        return contract.get("entities") instanceof List<?> list ? list.stream().map(String::valueOf).toList() : List.of();
    }

    private static void addUrl(Set<String> urls, Set<String> hosts, Object url) {
        if (url == null || String.valueOf(url).isBlank()) return;
        urls.add(SourceEvidenceLedger.canonical(String.valueOf(url)));
        hosts.add(SourceEvidenceLedger.host(String.valueOf(url)));
    }

    /**
     * Identifier-like tokens of the required entities: tokens containing a digit, or capitalized
     * words (proper names). Generic descriptive words are not enforced, so a deliverable written in
     * another language than the entity list is not rejected for translating "specifications".
     */
    static List<String> salientTokens(Object entities) {
        var salient = new LinkedHashSet<String>();
        if (!(entities instanceof List<?> list)) return List.of();
        for (Object entity : list) {
            for (String part : decimals(String.valueOf(entity)).split("[^\\p{L}\\p{N}.]+")) {
                String raw = part.replaceAll("^\\.+|\\.+$", "");
                if (raw.length() < 2 || raw.contains(".") && !raw.matches("\\d+(\\.\\d+)+")) continue;
                boolean identifier = raw.chars().anyMatch(Character::isDigit) || Character.isUpperCase(raw.codePointAt(0));
                if (identifier) salient.add(fold(raw));
            }
        }
        return List.copyOf(salient);
    }

    /**
     * Salient entity terms that occur nowhere in the given conversation text. Entities must be copied
     * from the conversation; a term the user (or prior assistant/agent output) never mentioned is a
     * router hallucination that would redirect the research to another subject.
     */
    /** Identifier-like terms (codes with digits, capitalized names) of {@code text} that occur in {@code conversation}. */
    static List<String> groundedTerms(String text, String conversation) {
        var conversationTokens = tokens(conversation);
        var result = new java.util.LinkedHashMap<String, String>();
        for (String part : decimals(text == null ? "" : text).split("[^\\p{L}\\p{N}.]+")) {
            String raw = part.replaceAll("^\\.+|\\.+$", "");
            if (raw.length() < 2 || raw.contains(".") && !raw.matches("\\d+(\\.\\d+)+")) continue;
            boolean identifier = raw.chars().anyMatch(Character::isDigit) || Character.isUpperCase(raw.codePointAt(0));
            if (identifier && present(fold(raw), conversationTokens)) result.putIfAbsent(fold(raw), raw);
        }
        return List.copyOf(result.values());
    }

    /** Identifier tokens (containing digits) of {@code source} that {@code decision} no longer mentions. */
    static List<String> droppedIdentifiers(String source, String decision) {
        var kept = tokens(decision);
        var dropped = new java.util.LinkedHashSet<String>();
        for (String token : tokens(source))
            if (token.length() >= 2 && token.chars().anyMatch(Character::isDigit) && !present(token, kept)) dropped.add(token);
        // A decimal token also yields its pieces ("6.0" -> "6", "0"); report only the whole identifier.
        return dropped.stream().filter(t -> dropped.stream().noneMatch(o -> !o.equals(t) && o.contains(".") && java.util.Arrays.asList(o.split("\\.")).contains(t))).toList();
    }

    /**
     * Mid-sentence capitalized names in {@code text} that occur nowhere in {@code grounding}
     * (conversation plus the router's own catalog/policy). Sentence-initial words are ignored.
     */
    private static final Set<String> CALENDAR_WORDS = Set.of("january", "february", "march", "april", "may", "june", "july", "august", "september",
            "october", "november", "december", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
            "today", "tomorrow", "yesterday", "christmas", "easter", "new", "year");

    static List<String> ungroundedNames(String text, String grounding) {
        var known = tokens(grounding);
        var result = new java.util.LinkedHashSet<String>();
        for (String sentence : (text == null ? "" : text).split("(?<=[.!?:;])\\s+|\\n")) {
            String[] words = sentence.strip().split("[^\\p{L}\\p{N}]+");
            for (int i = 1; i < words.length; i++) {
                String word = words[i];
                if (word.length() < 3 || !Character.isUpperCase(word.codePointAt(0)) || word.chars().anyMatch(Character::isDigit) || word.length() <= 4 && word.equals(word.toUpperCase(Locale.ROOT))) continue;
                if (CALENDAR_WORDS.contains(word.toLowerCase(Locale.ROOT))) continue; // "December" for "grudnia" is a translation, not a name
                if (!present(fold(word), known)) result.add(word);
            }
        }
        return List.copyOf(result);
    }

    static List<String> ungrounded(Object entities, String conversation) {
        // Short all-caps codes (ISO currency/country codes, acronyms) are legitimate normalizations of user words.
        Object names = entities instanceof List<?> list ? list.stream().map(e -> String.valueOf(e).replaceAll("(?<![\\p{L}\\p{N}])\\p{Lu}{2,4}(?![\\p{L}\\p{N}])", " ")).toList() : entities;
        return missing(salientTokens(names), tokens(conversation));
    }

    /**
     * Identifier tokens (containing digits, e.g. model or engine codes) are mandatory. Alphabetic
     * names tolerate translation or omission of a minority (a leading descriptive word), but not the
     * absence of most of them.
     */
    static List<String> missing(List<String> salient, Set<String> haystack) {
        var identifiers = salient.stream().filter(t -> t.chars().anyMatch(Character::isDigit)).toList();
        var names = salient.stream().filter(t -> t.chars().noneMatch(Character::isDigit)).toList();
        var result = new ArrayList<String>(identifiers.stream().filter(t -> !present(t, haystack)).toList());
        var missingNames = names.stream().filter(t -> !present(t, haystack)).toList();
        if (!names.isEmpty() && missingNames.size() * 2 > names.size()) result.addAll(missingNames);
        return result;
    }

    private static Set<String> tokens(String text) {
        var result = new LinkedHashSet<String>();
        for (String part : decimals(fold(text)).split("[^a-z0-9.]+")) {
            String token = part.replaceAll("^\\.+|\\.+$", "");
            if (token.isEmpty()) continue;
            result.add(token);
            if (token.contains(".")) for (String piece : token.split("\\.+")) if (!piece.isEmpty()) result.add(piece);
        }
        return result;
    }

    /** Treats a decimal comma between digits ("6,0") like a decimal point. */
    private static String decimals(String value) {
        return value.replaceAll("(?<=\\d),(?=\\d)", ".");
    }

    /** Whole-token match; alphabetic names of 4+ letters may carry inflectional suffixes. */
    private static boolean present(String token, Set<String> haystack) {
        if (haystack.contains(token)) return true;
        boolean alphabetic = token.chars().allMatch(Character::isLetter);
        if (alphabetic && token.length() >= 4) return haystack.stream().anyMatch(word -> word.startsWith(token) && word.length() <= token.length() + 4
                // Inflected forms change endings ("Warszawa" / "warszawie" / "Warszawy"): share all but the last two letters.
                || token.length() >= 5 && Math.abs(word.length() - token.length()) <= 3 && commonPrefix(word, token) >= Math.max(4, token.length() - 2)
                // Cross-language spelling of the same stem ("British" / "brytyjskiego", "Warsaw" / "warszawie").
                || token.length() >= 5 && word.length() >= 5 && stem(word).startsWith(stem(token).substring(0, Math.min(4, stem(token).length())))
                        && stem(token).length() >= 4);
        return false;
    }

    private static int commonPrefix(String a, String b) {
        int n = Math.min(a.length(), b.length()), i = 0;
        while (i < n && a.charAt(i) == b.charAt(i)) i++;
        return i;
    }

    /** Spelling skeleton shared by Polish and English forms of a name; used only for 4-letter stem matching. */
    private static String stem(String word) {
        return word.replace("sz", "sh").replace("cz", "ch").replace('y', 'i').replace('j', 'i').replace('w', 'v');
    }

    private static String fold(String value) {
        String decomposed = Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFKD).replaceAll("\\p{M}+", "");
        return decomposed.replace('ł', 'l').replace('Ł', 'L').toLowerCase(Locale.ROOT);
    }
}

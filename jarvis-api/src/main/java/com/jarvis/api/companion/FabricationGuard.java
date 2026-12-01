package com.jarvis.api.companion;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Production 2026-12-01 17:53: Gmail returned real messages, but the worker reported invented ones
 * ("pmt@example.com", "Faktura nr 1234") and they reached the user. A worker report may only name e-mail
 * addresses that a tool actually returned in this task (or that the user wrote). Applies to every worker,
 * private or public: an address is a precise identifier, never something to paraphrase or guess.
 */
final class FabricationGuard {
    private static final Pattern EMAIL = Pattern.compile("[\\p{L}\\p{N}._%+-]+@[\\p{L}\\p{N}.-]+\\.[A-Za-z]{2,}");
    private static final ObjectMapper JSON = new ObjectMapper();

    /** Addresses in the worker's report that no tool returned and the user did not write; empty when grounded. */
    static List<String> unobservedAddresses(String report, List<Map<String, Object>> rows, String userText) {
        var named = new LinkedHashSet<String>();
        var matcher = EMAIL.matcher(Objects.toString(report, ""));
        while (matcher.find()) named.add(matcher.group().toLowerCase(Locale.ROOT).replaceAll("[.]+$", ""));
        if (named.isEmpty()) return List.of();
        String observed;
        try { observed = JSON.writeValueAsString(rows).toLowerCase(Locale.ROOT); } catch (Exception e) { observed = String.valueOf(rows).toLowerCase(Locale.ROOT); }
        String user = Objects.toString(userText, "").toLowerCase(Locale.ROOT);
        var missing = new ArrayList<String>();
        for (String address : named) if (!observed.contains(address) && !user.contains(address)) missing.add(address);
        return missing;
    }

    static String feedback(List<String> unobserved) {
        return "Your report names e-mail addresses that no tool returned in this task: " + String.join(", ", unobserved)
                + ". Never invent, guess or use example data. Re-read the actual tool output (output__read) and report only the "
                + "messages, senders, subjects and dates it contains. If the tool returned fewer items than requested, say how many it returned.";
    }

    private FabricationGuard() {}
}

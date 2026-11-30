package com.jarvis.api.companion;

import com.jarvis.common.companion.AutonomousOrchestration.Reference;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Language-independent support for the chat convention of correcting a typo by sending only the
 * corrected word marked with an asterisk ("word*" or "*word"). Core finds the most similar word of the
 * user's own previous message by edit distance and offers the corrected sentence to the semantic
 * router as reference data; the model still decides the intent. No phrase lists are involved.
 */
final class CorrectionCandidate {
    private CorrectionCandidate() {}

    static Optional<Map<String, String>> resolve(String current, List<Reference> history) {
        if (current == null) return Optional.empty();
        String value = current.strip();
        if (!value.matches("\\*?[\\p{L}\\p{N}'-]{2,40}\\*?") || !(value.startsWith("*") || value.endsWith("*"))) return Optional.empty();
        String word = value.replace("*", "");
        var previous = history.stream().filter(r -> "USER".equals(r.role())).reduce((a, b) -> b);
        if (previous.isEmpty()) return Optional.empty();
        String text = previous.get().text();
        String best = null;
        double bestScore = Double.MAX_VALUE;
        for (String token : text.split("[^\\p{L}\\p{N}'-]+")) {
            if (token.length() < 2 || fold(token).equals(fold(word))) continue;
            double score = (double) distance(fold(token), fold(word)) / Math.max(token.length(), word.length());
            if (score < bestScore) { bestScore = score; best = token; }
        }
        if (best == null || bestScore > 0.5) return Optional.empty();
        String corrected = text.replaceFirst("(?<![\\p{L}\\p{N}])" + java.util.regex.Pattern.quote(best) + "(?![\\p{L}\\p{N}])", java.util.regex.Matcher.quoteReplacement(word));
        return Optional.of(Map.of("previousUserMessage", text, "replacedWord", best, "correction", word, "correctedPreviousMessage", corrected));
    }

    private static String fold(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT);
    }

    private static int distance(String a, String b) {
        int[] previous = new int[b.length() + 1], next = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) previous[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            next[0] = i;
            for (int j = 1; j <= b.length(); j++)
                next[j] = Math.min(Math.min(next[j - 1] + 1, previous[j] + 1), previous[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
            int[] swap = previous; previous = next; next = swap;
        }
        return previous[b.length()];
    }
}

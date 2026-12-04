package com.jarvis.core.calendar;

import com.jarvis.core.google.GoogleException;

import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Resolve one Google Calendar/Tasks target without using API ordering as a tiebreaker. */
final class GoogleNamedTarget {
    private GoogleNamedTarget() {
    }

    static <T> T select(List<T> targets, String input, String kind, Function<T, String> id, Function<T, String> name) {
        String raw = input.strip();
        String normalized = raw.toLowerCase(Locale.ROOT);
        List<T> candidates = targets.stream().filter(target -> id.apply(target).equals(raw)).toList();
        if (candidates.isEmpty()) {
            candidates = targets.stream().filter(target -> name.apply(target).equalsIgnoreCase(raw)).toList();
        }
        if (candidates.isEmpty()) {
            candidates = targets.stream().filter(target -> name.apply(target).toLowerCase(Locale.ROOT).contains(normalized)).toList();
        }
        if (candidates.isEmpty()) {
            String names = targets.stream().map(name).collect(Collectors.joining(", "));
            throw new GoogleException("No " + kind + " named " + raw + ". Available: " + names);
        }
        if (candidates.size() > 1) {
            String names = candidates.stream().map(name).distinct().collect(Collectors.joining(", "));
            throw new GoogleException("Ambiguous " + kind + " named " + raw + ". Matches: " + names
                    + ". Specify the full name or exact ID; no target was selected.");
        }
        return candidates.getFirst();
    }
}

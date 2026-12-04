package com.jarvis.common.time;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/** Polish calendar date grounding shared by the semantic router and the calendar tool. */
public final class PolishCalendarDate {
    private static final Map<String, Integer> MONTHS = Map.ofEntries(
            Map.entry("stycznia", 1), Map.entry("lutego", 2), Map.entry("marca", 3), Map.entry("kwietnia", 4),
            Map.entry("maja", 5), Map.entry("czerwca", 6), Map.entry("lipca", 7), Map.entry("sierpnia", 8),
            Map.entry("września", 9), Map.entry("wrzesnia", 9), Map.entry("października", 10), Map.entry("pazdziernika", 10),
            Map.entry("listopada", 11), Map.entry("grudnia", 12));
    private static final Pattern DATE = Pattern.compile(
            "(?iu)(?<![\\p{L}\\p{N}-])([0-9]{1,2})\\p{Zs}*(" + String.join("|", MONTHS.keySet())
                    + ")(?:\\s+([0-9]+)(?:\\s*(?:roku|r\\.?))?)?(?![\\p{L}\\p{N}])");

    private PolishCalendarDate() {
    }

    /** Resolves a complete named date, never guessing a different year for a past date. */
    public static Optional<LocalDate> parse(String value, LocalDate today) {
        var matcher = DATE.matcher(value.strip());
        return matcher.matches() ? Optional.of(resolve(matcher, today)) : Optional.empty();
    }

    /** Absolute single-date mentions; an invalid date produces no hint. Never treat hints as intent or permission. */
    public static List<Mention> mentions(String message, LocalDate today) {
        var matcher = DATE.matcher(message);
        var matches = new ArrayList<Mention>();
        while (matcher.find()) {
            try {
                matches.add(new Mention(matcher.group(), resolve(matcher, today)));
            } catch (DateTimeException ignored) {
                // Leave invalid user input to the caller's clarification and tool argument validation.
            }
        }
        return List.copyOf(matches);
    }

    private static LocalDate resolve(MatchResult date, LocalDate today) {
        String year = date.group(3);
        if (year != null && !year.matches("[1-9][0-9]{3}")) {
            throw new DateTimeException("Expected a four-digit year");
        }
        return LocalDate.of(year == null ? today.getYear() : Integer.parseInt(year),
                MONTHS.get(date.group(2).toLowerCase(Locale.ROOT)), Integer.parseInt(date.group(1)));
    }

    public record Mention(String text, LocalDate date) {
    }
}

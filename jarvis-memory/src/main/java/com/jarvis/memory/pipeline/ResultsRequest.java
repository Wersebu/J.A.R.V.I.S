package com.jarvis.memory.pipeline;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Recognizes the user accepting held results (ask-before-delivery). Deliberately narrow: a short
 * acceptance only counts as a reply to the offer itself; anywhere else the user must ask for the
 * results explicitly. Anything else goes through normal routing, so a new question is never swallowed.
 */
final class ResultsRequest {
    private static final String YES_WORDS = "tak|poprosz[eę]|pewnie|jasne|ok|okej|okay|dobrze|ch[eę]tnie|dawaj|pokaż|pokaz|wyświetl|wyswietl|yes|sure|please|go\\s+ahead|show(?:\\s+me)?";
    private static final Pattern ACCEPT = Pattern.compile(
            "^(?:no\\s+)?(?:" + YES_WORDS + ")(?:[\\s,!.]+(?:" + YES_WORDS + "|je|to|wszystko|wyniki|dane|them|it|the\\s+results|teraz|now))*[\\s.!]*$");
    private static final Pattern EXPLICIT = Pattern.compile(
            "(?U)^(?:(?:pokaż|pokaz|podaj|wyświetl|wyswietl|daj|przedstaw)(?:\\s+mi)?\\s+(?:te\\s+|tę\\s+|gotowe\\s+|już\\s+|juz\\s+)*(?:wyniki|dane|odpowied[zź]|rezultaty)"
                    + "|show(?:\\s+me)?\\s+(?:the\\s+)?(?:results|answer|data))\\b.*");

    static boolean matches(String message, boolean replyToOffer) {
        String text = message == null ? "" : message.strip().toLowerCase(Locale.ROOT);
        if (text.isEmpty() || text.length() > 80) return false;
        return replyToOffer && ACCEPT.matcher(text).matches() || EXPLICIT.matcher(text).matches();
    }

    private ResultsRequest() {}
}

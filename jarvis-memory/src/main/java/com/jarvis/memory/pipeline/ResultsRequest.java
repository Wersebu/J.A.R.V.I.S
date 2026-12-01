package com.jarvis.memory.pipeline;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Recognizes the user accepting held results (ask-before-delivery). A short reply to the offer itself is an
 * acceptance unless it declines or asks something else ("yup", "ok dawaj", "tak", "no pewnie"); production
 * 2026-12-01 21:07: "yup" was not on a word list, the results stayed held and the conversation invented
 * "no events". Anywhere else the user must ask for the results explicitly, so a new question is never swallowed.
 */
final class ResultsRequest {
    private static final Pattern DECLINE = Pattern.compile(
            "(?U)\\b(nie|nope|no thanks|nah|później|pozniej|potem|zaraz|wait|later|not now|stop|anuluj|cancel)\\b");
    /** A new request, not an answer to the offer: question words, commands or numbers. */
    private static final Pattern NEW_REQUEST = Pattern.compile(
            "(?U)\\b(podaj|sprawdź|sprawdz|ile|jak|jaka|jaki|jakie|co|kiedy|gdzie|kto|czy|zapisz|dodaj|wyślij|wyslij|policz|oblicz|znajdź|znajdz|"
                    + "przenieś|przenies|ustaw|what|how|when|where|who|which|check|find|add|send|calculate)\\b|\\d");
    private static final Pattern EXPLICIT = Pattern.compile(
            "(?U)^(?:(?:pokaż|pokaz|podaj|wyświetl|wyswietl|daj|przedstaw)(?:\\s+mi)?\\s+(?:te\\s+|tę\\s+|gotowe\\s+|już\\s+|juz\\s+)*(?:wyniki|dane|odpowied[zź]|rezultaty)"
                    + "|show(?:\\s+me)?\\s+(?:the\\s+)?(?:results|answer|data))\\b.*");

    static boolean matches(String message, boolean replyToOffer) {
        String text = message == null ? "" : message.strip().toLowerCase(Locale.ROOT);
        if (text.isEmpty() || text.length() > 80) return false;
        if (EXPLICIT.matcher(text).matches()) return true;
        if (!replyToOffer || DECLINE.matcher(text).find() || NEW_REQUEST.matcher(text).find() || text.contains("?")) return false;
        // A reply of up to four words to "Pokazać je teraz?" is an answer to that question.
        return text.split("[\\s,.!]+").length <= 4;
    }

    private ResultsRequest() {}
}

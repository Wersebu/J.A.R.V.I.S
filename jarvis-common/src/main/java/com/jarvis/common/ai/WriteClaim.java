package com.jarvis.common.ai;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Production 2026-12-01 19:59: after "wyrażam zgodę" only calendar CONNECT ran, yet the answer said
 * "Zapisano wydarzenie". A reply may claim a completed change (saved, added, created, moved, sent) only
 * when a write operation actually succeeded in that turn.
 */
public final class WriteClaim {
    private static final Pattern CLAIM = Pattern.compile("(?iuU)\\b("
            + "(?<!\\bnie )(zapisa|doda|utworzy|zaplanowa|wpisa|wysła|wysla|zmieni|usun|przesun|przesunął|przeniosł|przenios|ustawi|oznaczy|zaktualizowa)(łem|łam|lem|lam)"
            + "|(?<!\\bnie )usunięto"
            + "|(zapisano|dodano|utworzono|przeniesiono|zmieniono|ustawiono|oznaczono|wprowadzono) (wydarzenie|zadanie|spotkanie|przypomnienie|wiadomość|wiadomosc|zmian\\w*)"
            + "|(?<!\\bnie )(zostało|zostalo|została|zostala|zostały|zostaly) (zapisane|zapisana|dodane|dodana|utworzone|utworzona|przeniesione|przeniesiona|zmienione|zmieniona|ustawione|ustawiona|oznaczone|oznaczona|wysłane|wysłana|wyslane|wyslana|usunięte|usunięta|zaktualizowane|zaktualizowana)"
            + "|(wydarzenie|zadanie|spotkanie|przypomnienie|wiadomość|wiadomosc) (zostało |zostalo )?(zapisane|dodane|utworzone|przeniesione|wysłane|wyslane)"
            + "|i(?:'ve| have)? (?:added|created|saved|scheduled|moved|sent)|(?:event|task|meeting|message) (?:was |has been )?(?:added|created|saved|scheduled|moved|sent))\\b");
    /** Operations that change account wiring, not the user's data. */
    private static final Set<String> NOT_DATA_WRITES = Set.of("CONNECT", "DISCONNECT", "STATUS");

    /** @return whether the text states that a change to the user's data was completed */
    public static boolean claims(String text) {
        return text != null && CLAIM.matcher(text).find();
    }

    /** @return whether a successful tool result actually changed the user's data */
    public static boolean dataWrite(boolean success, boolean changed, String operation) {
        return success && changed && !NOT_DATA_WRITES.contains(String.valueOf(operation).toUpperCase(Locale.ROOT));
    }

    /** Honest replacement shown instead of an unsupported completion claim. */
    public static String notPerformed(String userText) {
        boolean english = userText != null && !userText.matches("(?s).*[ąćęłńóśźżĄĆĘŁŃÓŚŹŻ].*")
                && userText.matches("(?is).*\\b(the|and|please|add|save|create|schedule|my)\\b.*");
        return english
                ? "Nothing was saved: no write operation was executed in this reply. Ask again and I will run it; if Google needs your permission, a consent window will appear on your PC."
                : "Nic nie zostało zapisane: w tej odpowiedzi nie wykonałem żadnej operacji zapisu. Ponów prośbę, a wykonam ją — jeśli Google będzie potrzebował Twojej zgody, na PC pojawi się okno zgody.";
    }

    private WriteClaim() {}
}

package com.jarvis.common.ai;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WriteClaimTest {
    @Test
    void completionClaimsAreRecognized() {
        for (String claim : new String[]{"Zapisano wydarzenie: obiad u babci Patrycji w dniu 26 grudnia.", "Dodałem obiad do kalendarza.",
                "Wydarzenie zostało dodane.", "Przeniosłem spotkanie na 15:00.", "I've added the event.", "The event was created.", "Zapisano zmianę: wydarzenie zostało oznaczone jako rodzinne.", "Ustawiłem wydarzenie jako rodzinne."}) {
            assertTrue(WriteClaim.claims(claim), claim);
        }
    }

    @Test
    void readsAndRefusalsAreNotClaims() {
        for (String text : new String[]{"Na grudzień zaplanowano: Wyjazd Grudzien, Wigilia.", "Utworzono 3 grudnia 2026 (data maila).",
                "Kurs EUR 4,4522 PLN", "Nie mogę dodać wydarzenia bez Twojej zgody.", "Nic nie zostało zapisane.", "Nie zapisałem tego wydarzenia.", WriteClaim.notPerformed("zapisz obiad")}) {
            assertFalse(WriteClaim.claims(text), text);
        }
    }

    @Test
    void connectingAnAccountIsNotADataWrite() {
        assertFalse(WriteClaim.dataWrite(true, true, "CONNECT"));
        assertFalse(WriteClaim.dataWrite(true, false, "CREATE"), "declined or unchanged");
        assertTrue(WriteClaim.dataWrite(true, true, "CREATE"));
        assertTrue(WriteClaim.notPerformed("zapisz obiad u babci patrycji na 26 grudnia").startsWith("Nic nie zostało zapisane"));
    }
}

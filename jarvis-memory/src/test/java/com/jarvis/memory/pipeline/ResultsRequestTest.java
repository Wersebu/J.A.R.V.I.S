package com.jarvis.memory.pipeline;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResultsRequestTest {
    @Test
    void shortAcceptanceCountsOnlyAsReplyToTheOffer() {
        for (String yes : new String[]{"tak", "Tak!", "tak, pokaż", "Tak poproszę", "pokaż", "ok", "jasne, dawaj", "yes please", "show me", "yup", "no pewnie", "spoko", "dobra dawaj", "ta"}) {
            assertTrue(ResultsRequest.matches(yes, true), yes);
            assertFalse(ResultsRequest.matches(yes, false), yes);
        }
    }

    @Test
    void explicitRequestWorksAnytime() {
        assertTrue(ResultsRequest.matches("pokaż wyniki", false));
        assertTrue(ResultsRequest.matches("Podaj mi te dane", false));
        assertTrue(ResultsRequest.matches("show me the results", false));
        assertTrue(ResultsRequest.matches("pokaż odpowiedź", false), "word ending in a Polish letter");
    }

    @Test
    void newQuestionsAndRefusalsAreNeverSwallowed() {
        for (String other : new String[]{"nie", "później", "podaj pogodę na jutro", "ile wynosi 5*5/5", "tak, a jaka jest pogoda w Krakowie?", "pokaż mi kalendarz na styczeń", "nie teraz", "co mamy jutro", "zapisz obiad", "nope"}) {
            assertFalse(ResultsRequest.matches(other, true), other);
        }
    }
}

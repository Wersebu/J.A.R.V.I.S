package com.jarvis.common.time;

import org.junit.jupiter.api.Test;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PolishCalendarDateTest {
    private static final LocalDate NOW = LocalDate.of(2026, 12, 4);

    @Test
    void omittedYearUsesClockYearEvenWhenTheDateHasPassed() {
        assertEquals(LocalDate.of(2026, 1, 2), PolishCalendarDate.parse("2 stycznia", NOW).orElseThrow());
        assertEquals(LocalDate.of(2027, 12, 31),
                PolishCalendarDate.parse("31 grudnia", LocalDate.of(2027, 1, 1)).orElseThrow());
    }

    @Test
    void explicitYearIsNotReplacedByCurrentYear() {
        assertEquals(LocalDate.of(2025, 12, 31), PolishCalendarDate.parse("31 grudnia 2025 roku", NOW).orElseThrow());
    }

    @Test
    void fullPromptKeepsExactExplicitAndImplicitMentions() {
        assertEquals(List.of(new PolishCalendarDate.Mention("31grudnia 2026 roku", LocalDate.of(2026, 12, 31))),
                PolishCalendarDate.mentions("sprawdź co mamy zaplanowane na 31grudnia 2026 roku", NOW));
        assertEquals(List.of(new PolishCalendarDate.Mention("31 grudnia", LocalDate.of(2026, 12, 31))),
                PolishCalendarDate.mentions("a 31 grudnia?", NOW));
    }

    @Test
    void invalidDatesNeverCreateHints() {
        assertThrows(DateTimeException.class, () -> PolishCalendarDate.parse("29 lutego 2026", NOW));
        assertTrue(PolishCalendarDate.mentions("31 listopada 2026 i 31 grudnia 202", NOW).isEmpty());
    }
}

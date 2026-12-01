package com.jarvis.tools.information;

import com.jarvis.tools.ToolRequest;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Production 2026-12-01 02:47: an unpublished currency (HRK) was reported like an outage, so no rate at all was delivered. */
class ExchangeRateFailureTest {
    private ToolRequest rate(String currency) {
        return new ToolRequest("exchange", "RATE", "c", "r", "", "", Map.of("currency", currency));
    }

    @Test
    void unpublishedCurrencyIsReportedAsItsOwnCaseNotAnOutage() {
        var http = mock(InformationHttpClient.class);
        when(http.get(any(URI.class))).thenThrow(new IllegalStateException("INFORMATION_FETCH_FAILED", new IllegalStateException("INFORMATION_HTTP_404")));
        var result = new ExchangeRateTool(http).execute(rate("HRK"));
        assertFalse(result.success());
        assertEquals("CURRENCY_NOT_PUBLISHED", result.errorCode());
        assertTrue(result.errorMessage().contains("only HRK") && result.errorMessage().contains("other currencies are unaffected"), result.errorMessage());
        assertTrue(result.errorMessage().contains("withdrawn or replaced") && result.errorMessage().contains("Never substitute"));
    }

    private static com.fasterxml.jackson.databind.JsonNode nbp(String code, String date) throws Exception {
        return new com.fasterxml.jackson.databind.ObjectMapper().readTree("{\"code\":\"" + code + "\",\"rates\":[{\"no\":\"252/A/NBP/2022\",\"effectiveDate\":\"" + date + "\",\"mid\":0.6224}]}");
    }

    /** Production 2026-12-01 16:30: NBP still serves HRK's last rate (2022-12-30); it was shown as "current on 01.12.2026". */
    @Test
    void lastRateOfDiscontinuedCurrencyIsMarkedHistorical() throws Exception {
        var http = mock(InformationHttpClient.class);
        when(http.get(any(URI.class))).thenReturn(nbp("HRK", "2022-12-30"));
        var result = new ExchangeRateTool(http).execute(rate("HRK"));
        assertTrue(result.success(), "the historical value itself is real data");
        assertEquals("NO_LONGER_PUBLISHED", result.data().get("rateStatus"));
        assertEquals("2022-12-30", result.data().get("effectiveDate"));
        assertTrue(result.message().contains("no longer published"), result.message());
        assertTrue(String.valueOf(result.data().get("guidance")).contains("NOT a current one"));
    }

    @Test
    void recentRateIsCurrent() throws Exception {
        var http = mock(InformationHttpClient.class);
        when(http.get(any(URI.class))).thenReturn(nbp("EUR", java.time.LocalDate.now(java.time.ZoneId.of("Europe/Warsaw")).minusDays(3).toString()));
        var result = new ExchangeRateTool(http).execute(rate("EUR"));
        assertEquals("CURRENT", result.data().get("rateStatus"));
    }

    @Test
    void serviceFailureStaysDistinct() {
        var http = mock(InformationHttpClient.class);
        when(http.get(any(URI.class))).thenThrow(new IllegalStateException("INFORMATION_FETCH_FAILED", new java.io.IOException("connect timed out")));
        var result = new ExchangeRateTool(http).execute(rate("EUR"));
        assertEquals("EXCHANGE_UNAVAILABLE", result.errorCode());
        assertTrue(result.errorMessage().contains("Report other obtained rates"));
    }
}

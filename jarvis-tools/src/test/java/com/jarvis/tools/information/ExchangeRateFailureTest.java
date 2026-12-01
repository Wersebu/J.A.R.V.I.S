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

    @Test
    void serviceFailureStaysDistinct() {
        var http = mock(InformationHttpClient.class);
        when(http.get(any(URI.class))).thenThrow(new IllegalStateException("INFORMATION_FETCH_FAILED", new java.io.IOException("connect timed out")));
        var result = new ExchangeRateTool(http).execute(rate("EUR"));
        assertEquals("EXCHANGE_UNAVAILABLE", result.errorCode());
        assertTrue(result.errorMessage().contains("Report other obtained rates"));
    }
}

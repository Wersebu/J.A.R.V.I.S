package com.jarvis.common.ai;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Content limits follow the engine's real per-request context instead of a fixed 8k calibration. */
class ModelContextBudgetScaleTest {
    private static InferenceControl engine(int slotTokens) {
        var control = mock(InferenceControl.class);
        when(control.selection()).thenReturn(new InferenceControl.Selection("cfg", "llamacpp", "m", Map.of()));
        when(control.contextPerRequest(any())).thenReturn(slotTokens);
        return control;
    }

    @Test
    void currentProductionSlotKeepsTheCalibratedLimits() {
        assertEquals(12000, ModelContextBudget.scaled(12000, engine(8192)));
        assertEquals(2500, ModelContextBudget.scaled(2500, engine(4096)), "never below the baseline; the token budget check still guards");
    }

    @Test
    void largerSlotsGrowLimitsProportionally() {
        assertEquals(48000, ModelContextBudget.scaled(12000, engine(32768)));
        assertEquals(60, ModelContextBudget.scaled(15, engine(32768)));
    }

    @Test
    void unknownEngineFallsBackToBaseline() {
        assertEquals(600, ModelContextBudget.scaled(600, null));
        var broken = mock(InferenceControl.class);
        when(broken.selection()).thenThrow(new IllegalStateException("no engine"));
        assertEquals(600, ModelContextBudget.scaled(600, broken));
    }
}

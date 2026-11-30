package com.jarvis.common.companion;

import java.util.function.Supplier;

/**
 * Marks the current worker execution as a public-information research deliverable (declared by its
 * Core deliverable contract), so research-specific guidance is applied proportionally instead of to
 * every lookup that merely has web tools in scope.
 */
public final class ResearchScope {
    private static final ThreadLocal<Boolean> ACTIVE = new ThreadLocal<>();
    private ResearchScope() {}

    public static boolean active() { return Boolean.TRUE.equals(ACTIVE.get()); }

    public static <T> T call(boolean research, Supplier<T> work) {
        Boolean previous = ACTIVE.get();
        ACTIVE.set(research);
        try { return work.get(); }
        finally { if (previous == null) ACTIVE.remove(); else ACTIVE.set(previous); }
    }
}

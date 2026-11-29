package com.jarvis.common.companion;

import java.util.Map;

/** Admission only: never evicts active work or assumes unknown VRAM is free. */
public final class ResourcePressure {
    private ResourcePressure() {}
    public static boolean allows(Map<String,Object> sample, long freeRam, long freeVram) {
        if (sample == null || !"AVAILABLE".equals(sample.get("status"))) return freeRam == 0 && freeVram == 0;
        if(sample.get("totalHostRamBytes") instanceof Number total)freeRam=Math.max(freeRam,total.longValue()/20);
        if (freeRam > 0 && (!(sample.get("availableHostRamBytes") instanceof Number n) || n.longValue() < freeRam)) return false;
        if (freeVram > 0) {
            if (!(sample.get("gpus") instanceof java.util.List<?> gpus) || gpus.isEmpty()) return false;
            // Conservative for multi-GPU deployments: every participating device must retain reserve.
            for (Object gpu : gpus) if (!(gpu instanceof Map<?,?> m) || !(m.get("freeBytes") instanceof Number n) || n.longValue() < freeVram) return false;
        }
        return true;
    }
    public static boolean heapAvailable(long minimum) {
        Runtime r = Runtime.getRuntime();
        return r.maxMemory() - (r.totalMemory() - r.freeMemory()) >= Math.max(minimum, r.maxMemory() / 20);
    }
}

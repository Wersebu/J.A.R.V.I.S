package com.jarvis.common.auth;

/** Server-owned grants, looked up at execution time, never supplied by a model. */
public interface UserAccessPolicy {
    boolean permits(String userId, String permission);
    default void require(String userId, String permission) {
        if (!permits(userId, permission)) throw new SecurityException("Permission denied: " + permission);
    }
}

package com.jarvis.common.ai;

/** Server-side secret storage. Credentials must never be included in selection/state DTOs. */
public interface InferenceCredentialStore {
    String openAiKey();
    void saveOpenAiKey(String key);
}

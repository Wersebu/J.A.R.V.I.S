package com.jarvis.common.ai;

/** Core-owned, stage-local generation instructions. Never part of editable identity. */
public final class ResponseGenerationContract {
    private ResponseGenerationContract() {}

    public static String visible(boolean structured) {
        return structured
                ? "ACTIVE_RESPONSE_CONTRACT: visible-schema. Return ONLY JSON matching the supplied schema. Write action DIRECT FIRST, then the complete user-visible answer in answer. No private reasoning, technical arguments or wrappers inside answer. No external operations are available."
                : "ACTIVE_RESPONSE_CONTRACT: visible-native. Return the complete user-facing answer using the native conversation__answer call only. This is a response envelope, not an executable action. Do not return JSON response envelopes in content. Do not return operational arguments or reasoning as answer.";
    }

    public static String routing(boolean nativeCall) {
        return nativeCall
                ? "ACTIVE_RESPONSE_CONTRACT: routing-native. Return the operational decision using the native orchestration__decide call and its supplied argument schema. Do not print a JSON decision in content. No executable operations are authorized at this stage."
                : "ACTIVE_RESPONSE_CONTRACT: routing-schema. Return exactly one JSON object matching the supplied schema, with action before answer. This is an operational decision, not prose or an executable tool invocation.";
    }
}

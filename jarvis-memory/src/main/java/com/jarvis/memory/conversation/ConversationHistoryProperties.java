package com.jarvis.memory.conversation;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration for short-term conversation context.
 */
@ConfigurationProperties(prefix = "jarvis.conversation.history")
public record ConversationHistoryProperties(
        boolean enabled,
        int maxMessages,
        int maxCharacters,
        boolean includeToolResults,
        boolean includeSystemEvents,
        boolean includeThinking
) {

    /**
     * Creates validated defaults.
     */
    public ConversationHistoryProperties {
        maxMessages = Math.max(0, maxMessages);
        maxCharacters = Math.max(0, maxCharacters);
    }
}

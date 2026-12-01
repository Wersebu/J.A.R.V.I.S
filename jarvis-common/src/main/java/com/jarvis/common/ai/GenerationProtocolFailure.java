package com.jarvis.common.ai;

import java.util.Optional;
import java.util.Set;

/**
 * Engine-neutral classification of a failure that concerns the generation <em>protocol</em> (how a
 * response must be formatted or parsed: native tool calls, JSON schema/grammar, chat template)
 * rather than the model's decision content. Such failures are not fixed by repeating the same
 * mechanism or by asking the model to "repair" its answer; the caller should change the generation
 * strategy instead.
 */
public interface GenerationProtocolFailure {
    /** Backend-reported category, e.g. OUTPUT_PARSE_ERROR, TOOL_PROTOCOL_ERROR, SCHEMA_ERROR. */
    String category();

    Set<String> PROTOCOL_CATEGORIES = Set.of("OUTPUT_PARSE_ERROR", "TOOL_PROTOCOL_ERROR", "SCHEMA_ERROR", "CHAT_TEMPLATE_ERROR");

    /** The protocol category carried anywhere in the cause chain, if any. */
    static Optional<String> of(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof GenerationProtocolFailure typed && PROTOCOL_CATEGORIES.contains(typed.category())) return Optional.of(typed.category());
            if (cause.getCause() == cause) break;
        }
        return Optional.empty();
    }
}

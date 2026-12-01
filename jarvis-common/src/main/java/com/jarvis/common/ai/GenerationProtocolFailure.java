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

    /** How the rejected generation was requested; determines what the model must do differently. */
    enum Expected { TOOL_CALL, JSON_OBJECT, PLAIN_ANSWER }

    /**
     * Corrective feedback for the model after the inference server rejected its output. The server
     * returns no usable text in this case, so the feedback explains the rule that was broken and the
     * correct form, without inventing what the model wrote.
     */
    static String feedback(String category, Expected expected) {
        String rejected = "Your previous response was rejected by the inference server (" + category + ") before it reached J.A.R.V.I.S. Core, because it did not match the required output format. Nothing was executed. ";
        return rejected + switch (expected) {
            case TOOL_CALL -> "To use a tool, emit exactly one native function call addressed to an exact tool name from the provided list, with a single JSON object as its arguments that matches that tool's parameter schema (correct field names and types, no comments, no trailing text). Do not write the call or its JSON in the visible message text, do not invent tool names, and do not combine a tool call with a final answer in the same turn. If no tool is needed, reply with plain text only.";
            case JSON_OBJECT -> "Reply with exactly one JSON object that satisfies the required schema, as the whole visible answer: no prose, no code fences, no tool call, no channel or role markers.";
            case PLAIN_ANSWER -> "Reply with the final answer as plain natural-language text only: no tool calls, no JSON envelopes, no channel or role markers.";
        };
    }

    /** The protocol category carried anywhere in the cause chain, if any. */
    static Optional<String> of(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof GenerationProtocolFailure typed && PROTOCOL_CATEGORIES.contains(typed.category())) return Optional.of(typed.category());
            if (cause.getCause() == cause) break;
        }
        return Optional.empty();
    }
}

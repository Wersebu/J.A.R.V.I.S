package com.jarvis.inference;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.common.ai.GenerationProtocolFailure;
import com.jarvis.common.ai.ModelMessage;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.StringReader;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Production 2026-11-30 22:20: llama-server answered every routing attempt with an in-stream
 * "does not match the expected peg-native format" error that Core typed as a generic backend error,
 * so the router repeated the same incompatible mechanism. Separately, the GPT-OSS template drops
 * system messages after the first, so repair feedback never reached the model.
 */
class LlamaProtocolCompatibilityTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void pegNativeParserErrorFrameIsATypedProtocolFailure() {
        String sse = "data: {\"choices\":[{\"index\":0,\"delta\":{\"reasoning_content\":\"Need to route\"}}]}\n\n"
                + "data: {\"error\":{\"code\":500,\"message\":\"The model produced output that does not match the expected peg-native format\",\"type\":\"server_error\"}}\n\n";
        var failure = assertThrows(LlamaBackendError.class, () -> new OpenAiStreamDecoder(mapper).decode(new BufferedReader(new StringReader(sse)), e -> {}));
        assertEquals("OUTPUT_PARSE_ERROR", failure.category());
        assertEquals(java.util.Optional.of("OUTPUT_PARSE_ERROR"), GenerationProtocolFailure.of(new RuntimeException("wrapped", failure)));
    }

    @Test
    void httpErrorBodiesAreTypedTooAndKeepTheirCompatibilityPrefix() throws Exception {
        var body = mapper.readTree("{\"error\":{\"code\":500,\"message\":\"Failed to parse tool call arguments\",\"type\":\"server_error\"}}");
        var failure = LlamaBackendError.http(500, body, List.of());
        assertTrue(failure.getMessage().startsWith("BACKEND_HTTP_500: "));
        assertEquals("TOOL_PROTOCOL_ERROR", failure.category());
        assertTrue(GenerationProtocolFailure.of(failure).isPresent());
        var peg = LlamaBackendError.http(500, mapper.readTree("{\"error\":{\"message\":\"The model produced output that does not match the expected peg-native format\"}}"), List.of());
        assertEquals("OUTPUT_PARSE_ERROR", peg.category());
        assertTrue(GenerationProtocolFailure.of(LlamaBackendError.http(503, mapper.readTree("{\"error\":{\"message\":\"Loading model\"}}"), List.of())).isEmpty(),
                "availability errors are not protocol failures");
    }

    @Test
    void laterSystemMessagesSurviveTemplatesThatDropThem() {
        var input = List.of(ModelMessage.system("POLICY"), ModelMessage.system("INTEGRATION_STATE"), ModelMessage.user("REQUEST"),
                ModelMessage.assistant("draft", List.of()), ModelMessage.system("REPAIR"));
        var normalized = SystemMessageCompatibility.normalize(input, false);
        assertEquals(List.of("system", "user", "assistant", "user"), normalized.stream().map(ModelMessage::role).toList());
        assertEquals("POLICY\n\nINTEGRATION_STATE", normalized.getFirst().content());
        assertTrue(normalized.getLast().content().startsWith(SystemMessageCompatibility.LATER_PREFIX) && normalized.getLast().content().endsWith("REPAIR"));
        assertSame(input, SystemMessageCompatibility.normalize(input, true), "templates that render them are untouched");
    }
}

# ChatGPT Subscription Integration — Progress

## Branch: feature/chatgpt-subscription

### Completed

1. **Architecture analysis** — mapped existing AIProvider, InferenceEngineManager, BrainCatalog,
   WebSocket handler, MCP Bridge, and pipeline execution flow.

2. **SDK research** — verified Sign in with ChatGPT DevKit uses the Responses API
   (`POST /v1/responses`), not Chat Completions. Documented OAuth flow, streaming SSE events,
   model listing, and SDK limitations.

3. **Bridge protocol design** — defined `ChatGptSubscriptionBridgeGateway` interface with
   versioned WebSocket message types (CHATGPT_INFERENCE_REQUEST, CHATGPT_INFERENCE_EVENT, etc.).
   Protocol version 1.0.0.

4. **ChatGptSubscriptionEngine** (`jarvis-ollama`) — new AIProvider that:
   - Proxies inference to Windows via the bridge
   - Translates ModelMessage → Responses API input format
   - Converts system messages to instructions field
   - Handles streaming content, tool calls, cancellation
   - Checks stale configuration (engine + model match)
   - Reports TTFT, generation time, estimated token usage

5. **WebSocketChatGptSubscriptionGateway** (`jarvis-api`) — WebSocket-side implementation:
   - Sends typed frames via existing MCP bridge WebSocket
   - Collects streaming events until response.completed
   - Handles timeout, failure, stream_interrupted, disconnect
   - Request correlation by requestId with CountDownLatch

6. **InferenceEngineManager integration** — `chatgpt-subscription` recognized as a valid engine:
   - Model listing through bridge
   - Engine switching validates bridge availability and model existence
   - No parameter configuration (SDK doesn't allow it)
   - Residency reporting, state endpoint, parameter schema
   - Rollback to previous engine on switch failure

7. **BrainCatalog** — recognizes `chatgpt-subscription` for inference selection context

8. **JarvisWebSocketHandler** — dispatches CHATGPT_INFERENCE_EVENT and response messages;
   handles disconnect notifications to the ChatGPT bridge

9. **Tests** — 15 new tests (10 engine + 5 gateway), all passing.
   Full suite: 219 tests, 0 failures.

10. **Integration contract** — `docs/CHATGPT_WINDOWS_INTEGRATION.md` with complete
    protocol specification, OAuth requirements, error handling, and implementation checklist
    for the Windows client agent.

### Architecture Decisions

- **OAuth tokens stay on Windows** — Core never sees, stores, or proxies OAuth tokens.
  Windows handles all token refresh and secure storage (DPAPI).

- **Responses API, not Chat Completions** — the SDK mandates `POST /v1/responses` with
  `stream: true` and `store: false`. System messages become `instructions` or developer
  messages.

- **Reuse existing WebSocket** — ChatGPT bridge messages ride on the same persistent
  WebSocket as the MCP Bridge, dispatched by message type.

- **Token estimation only** — SDK doesn't reliably report usage. Estimates are clearly
  labeled as such, never as billing data.

- **Graceful fallback** — when Windows disconnects, conversation context is preserved
  in memory and the user can switch to a local model (Ollama/llama.cpp).

### Known Blockers / Limitations

- SDK is in **preview** — endpoints, supported fields, and limits may change.
- `stream_interrupted` observed on long responses in experimental testing.
- License is "Sign-in with ChatGPT DevKit Noncommercial License v1.0".
- No `temperature`, `top_p`, `max_output_tokens` configuration available.

### Files Changed

**New files:**
- `jarvis-common/.../ai/ChatGptSubscriptionBridgeGateway.java`
- `jarvis-ollama/.../inference/ChatGptSubscriptionEngine.java`
- `jarvis-api/.../websocket/WebSocketChatGptSubscriptionGateway.java`
- `jarvis-ollama/src/test/.../ChatGptSubscriptionEngineTest.java`
- `jarvis-api/src/test/.../WebSocketChatGptSubscriptionGatewayTest.java`
- `docs/CHATGPT_WINDOWS_INTEGRATION.md`
- `PROGRESS.md`

**Modified files:**
- `jarvis-brain-router/.../BrainCatalog.java` — recognize chatgpt-subscription engine
- `jarvis-ollama/.../InferenceEngineManager.java` — engine registration, model list, switching, state
- `jarvis-api/.../websocket/JarvisWebSocketHandler.java` — message dispatch, disconnect handling

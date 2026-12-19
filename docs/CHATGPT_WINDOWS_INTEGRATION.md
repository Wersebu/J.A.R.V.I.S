# ChatGPT Subscription — Windows Integration Contract

**Protocol version:** 1.0.0  
**Core module:** `jarvis-ollama` (`ChatGptSubscriptionEngine`), `jarvis-api` (`WebSocketChatGptSubscriptionGateway`)  
**Engine ID:** `chatgpt-subscription`

## Architecture Overview

```
┌──────────────────────────────────────────┐
│          Ubuntu Core (jarvis-core)       │
│                                          │
│  BrainCatalog ─► ChatGptSubscriptionEngine│
│       │              │                    │
│       │    WebSocketChatGptSubscription-  │
│       │         GatewayImpl              │
│       │              │                    │
│       └──── WebSocket ◄──────────────────┤
└──────────────┬───────────────────────────┘
               │ Existing persistent WebSocket
               │ (same as MCP Bridge)
┌──────────────▼───────────────────────────┐
│        Windows Client (Jarvis UI)        │
│                                          │
│  ChatGPT OAuth     Responses API Client  │
│  Token Store       POST /v1/responses    │
│  (Windows DPAPI)   GET /v1/models        │
│                                          │
└──────────────────────────────────────────┘
```

**Core never sees or stores ChatGPT OAuth tokens.** All token storage and refresh happens on the Windows device using Windows DPAPI. Core sends inference requests through the WebSocket; Windows makes the actual API calls.

## OAuth Requirements (Windows Side)

The Windows client must implement the Sign in with ChatGPT DevKit OAuth flow:

1. **Authorization URL:** `https://auth.openai.com/api/accounts/authorize`
2. **Token URL:** `https://auth.openai.com/api/accounts/oauth/token`
3. **Flow:** Authorization Code with PKCE (S256), public client
4. **Initial client_id:** `dynamic_agent_client` with `agent_name_hint` and `ext_agent_host_id`
5. **Save the issued `client_id`** returned in the first callback (oaiapp_... format)
6. **Redirect:** `http://127.0.0.1:{port}/auth/callback` (not `localhost`)
7. **Required scopes:** `openid profile email offline_access resource.invoke chatgpt.tokens.use.direct`
8. **Resource:** `resource=https://api.openai.com/v1`
9. **Confirm** `chatgpt.tokens.use.direct` is in granted scopes before using inference
10. **Token lifetimes:** access = 3600s, refresh = 30 days (replacement on each refresh)
11. **Storage:** per-credential file, keyed by issued client_id + account identity, `0600` permissions, Windows DPAPI encrypted
12. **Never log tokens.** Never send tokens to Core.

## WebSocket Protocol

All messages ride on the existing persistent WebSocket connection (the same one used for MCP Bridge). The Windows client dispatches by `type` field.

### Core → Windows Messages

#### CHATGPT_INFERENCE_REQUEST

Start a streaming inference through the user's ChatGPT subscription.

```json
{
  "type": "CHATGPT_INFERENCE_REQUEST",
  "requestId": "uuid",
  "payload": {
    "model": "gpt-6-luna",
    "input": [
      {"type": "message", "role": "user", "content": "Hello"},
      {"type": "function_call", "call_id": "call_1", "name": "fn", "arguments": "{}"},
      {"type": "function_call_output", "call_id": "call_1", "output": "result"}
    ],
    "tools": [
      {"type": "function", "name": "calendar__events", "description": "...", "parameters": {...}}
    ],
    "instructions": "You are J.A.R.V.I.S., ...",
    "stream": true,
    "store": false,
    "protocolVersion": "1.0.0"
  }
}
```

**Windows translates `payload` to a `POST /v1/responses` call:**
- `payload.model` → `model`
- `payload.input` → `input` (already in Responses API format)
- `payload.tools` → `tools`
- `payload.instructions` → `instructions`
- Always set `stream: true`, `store: false`
- Do NOT set `system` role messages — Core converts them to `instructions`
- Do NOT set `temperature`, `top_p`, `max_output_tokens` — SDK rejects them

#### CHATGPT_LIST_MODELS

```json
{
  "type": "CHATGPT_LIST_MODELS",
  "requestId": "uuid",
  "payload": {}
}
```

Windows calls `GET /v1/models`, filters entries where `visibility == "list"`, returns:

```json
{
  "type": "CHATGPT_LIST_MODELS_RESPONSE",
  "requestId": "uuid",
  "payload": {
    "models": [
      {"id": "gpt-6-luna", "displayName": "GPT-6 Luna", "capabilities": ["TEXT","STREAMING","TOOLS","VISION"]},
      {"id": "gpt-6.3-astra", "displayName": "GPT-6.3 Astra", "capabilities": ["TEXT","STREAMING","TOOLS"]}
    ]
  }
}
```

Use `slug` as `id` and `display_name` as `displayName`.

#### CHATGPT_CANCEL_GENERATION

```json
{
  "type": "CHATGPT_CANCEL_GENERATION",
  "requestId": "uuid",
  "payload": {}
}
```

Windows should abort the HTTP connection / SSE stream for the matching requestId.

#### CHATGPT_SESSION_STATUS

```json
{
  "type": "CHATGPT_SESSION_STATUS",
  "requestId": "uuid",
  "payload": {}
}
```

Response:

```json
{
  "type": "CHATGPT_SESSION_STATUS_RESPONSE",
  "requestId": "uuid",
  "payload": {
    "status": "AUTHENTICATED"
  }
}
```

Status values: `AUTHENTICATED`, `UNAUTHENTICATED`, `SESSION_EXPIRED`, `TOKEN_REFRESH_FAILED`

### Windows → Core Messages

#### CHATGPT_INFERENCE_EVENT

Streaming events sent as the Responses API SSE events arrive:

```json
{
  "type": "CHATGPT_INFERENCE_EVENT",
  "requestId": "uuid",
  "eventType": "content_delta",
  "text": "Cześć"
}
```

**Event types:**

| eventType | Fields | When |
|-----------|--------|------|
| `first_token` | `ttftMs` (long) | First SSE event from the API |
| `content_delta` | `text` (string) | `response.output_text.delta` |
| `tool_arguments_delta` | `text`, `callId`, `name` | Function call argument streaming |
| `tool_call_complete` | `callId`, `name` | Function call finished |
| `completed` | `finishReason`, `estimatedInputTokens`, `estimatedOutputTokens`, `totalDurationMs`, optional `toolCalls` array | `response.completed` |
| `failed` | `error`, `errorCode` | `response.failed` or API error |
| `stream_interrupted` | `reason` | Stream ended without `response.completed` |

**Tool calls in `completed` event:**
```json
{
  "eventType": "completed",
  "finishReason": "tool_calls",
  "toolCalls": [
    {"id": "call_abc", "name": "calendar__events", "arguments": {"day": "2026-12-26"}}
  ],
  "estimatedInputTokens": 150,
  "estimatedOutputTokens": 42,
  "totalDurationMs": 2100
}
```

## Responses API SSE → Protocol Event Mapping

The Windows client must map Responses API SSE events to `CHATGPT_INFERENCE_EVENT` messages:

| Responses API SSE event | Protocol `eventType` | Notes |
|-------------------------|---------------------|-------|
| (first SSE received) | `first_token` | Measure TTFT here |
| `response.output_text.delta` | `content_delta` | `delta` field → `text` |
| `response.function_call_arguments.delta` | `tool_arguments_delta` | `delta` → `text`, `item_id` → `callId`, `name` → `name` |
| `response.output_item.done` (function_call) | `tool_call_complete` | `item.call_id` → `callId`, `item.name` → `name` |
| `response.completed` | `completed` | Only success signal |
| `response.failed` | `failed` | `error` field → `error` |
| `response.incomplete` | `stream_interrupted` | Partial response |
| SSE connection dropped | `stream_interrupted` | No `response.completed` received |

**Important:** `response.completed` is the ONLY event that signals success. If the stream ends without it (network error, timeout), send `stream_interrupted`.

## Image Input Format

Core sends image data in `input_image` items with field `image_url` containing a data URI (`data:image/png;base64,...`). The Windows client should validate this matches the current Responses API schema before forwarding — the field name or structure may differ between API versions.

## Token Estimation

The Responses API does not reliably return token usage for subscription inference. Windows should:

1. Use `usage` from the SSE stream if available
2. Otherwise estimate: `input_tokens ≈ input_text_chars / 4`, `output_tokens ≈ output_text_chars / 4`
3. Always label these as **estimated** — Core displays them as estimates, not billing data

## Error Handling

### SDK-specific errors

| Error | Windows action | Core receives |
|-------|---------------|---------------|
| `subscription_sharing_usage_limit_exceeded` | Forward as `failed` event | `AIProviderException("CHATGPT_USAGE_LIMIT")` |
| `subscription_sharing_usage_unavailable` | Forward as `failed` event | `AIProviderException("CHATGPT_USAGE_UNAVAILABLE")` |
| Stream ends without `response.completed` | Send `stream_interrupted` | `AIProviderException("CHATGPT_STREAM_INTERRUPTED")` |
| HTTP 401 | Send `failed` with errorCode `SESSION_EXPIRED` | Triggers session status check |
| Token refresh fails | Send `failed` with errorCode `TOKEN_REFRESH_FAILED` | User prompted to re-authenticate |

### Bridge disconnection

When the Windows WebSocket disconnects:
- All in-flight requests receive `CHATGPT_BRIDGE_DISCONNECTED`
- Core can fall back to a local model (Ollama/llama.cpp) without losing conversation context
- The InferenceEngineManager handles fallback through the standard engine switching mechanism

### Reconnection

The same Windows instance reconnecting (same `instanceId`) preserves in-flight requests (90-second grace period from MCP Bridge). A new instance replaces and fails all pending requests.

## Engine Switching

Switch to ChatGPT subscription:
```
PUT /api/v1/inference/selection
{
  "engine": "chatgpt-subscription",
  "model": "gpt-6-luna",
  "parameters": {}
}
```

The model must be on the user's available model list (fetched through the bridge). No parameters are accepted — the SDK does not allow setting temperature, context size, etc.

Preferred model for conversation: `gpt-6-luna` (if available). Do not hardcode — query models dynamically.

## Security Model

### Per-user session isolation

Every inference request tracks the user identity (`jarvis.userId`) of the calling thread. Incoming `CHATGPT_INFERENCE_EVENT` frames are accepted only when the sending WebSocket session belongs to the same user who originated the request. Cross-user event injection is rejected with a warning log.

### Disconnect scope

When a Windows bridge disconnects, only that user's in-flight requests are failed — other users' active requests are not affected.

### Token separation

OAuth tokens are stored exclusively on the Windows device (DPAPI-encrypted). Core never receives, stores, caches, or logs any token material. The WebSocket carries only inference payloads and streaming events.

## Conversation and Task Integration

The ChatGPT subscription engine integrates with all existing Core modes:
- **Conversation mode:** Full streaming with barge-in support via CHAT_STEER/CHAT_CANCEL
- **Task mode:** Native tool calling through the Responses API's function tools
- **Model routing:** BrainCatalog resolves ChatGPT subscription brains when the engine is active
- **Context preservation:** Switching between ChatGPT subscription and local models does not lose conversation history — the pipeline rebuilds context from memory

## Limitations (SDK Preview)

1. `stream: true` and `store: false` are mandatory
2. No `system` role messages — use `instructions` or `developer` messages
3. No `previous_response_id` over HTTP — full history sent each time
4. Unsupported parameters: `temperature`, `top_p`, `max_output_tokens`, `max_tool_calls`
5. **Tool calling:** only `function` tools are supported. Unsupported: image generation, file search, Code Interpreter, computer use, web search, MCP
6. `response.completed` is the only success signal — no `completed` = failure
7. Long responses may end with `stream_interrupted` (`response.incomplete`) — handle as partial failure
8. Token usage is estimated, not official billing data
9. License: "Sign-in with ChatGPT DevKit Noncommercial License v1.0"
10. The SDK may limit concurrent requests per user and impose rate limits separate from API key billing

## Checklist for Windows Client Implementation

- [ ] OAuth flow with PKCE (S256), public client
- [ ] Save issued `client_id` from first callback
- [ ] Token refresh with replacement refresh tokens
- [ ] Secure storage with Windows DPAPI
- [ ] Handle WebSocket message dispatch by `type`
- [ ] Translate `CHATGPT_INFERENCE_REQUEST` → `POST /v1/responses`
- [ ] Stream SSE events back as `CHATGPT_INFERENCE_EVENT`
- [ ] Handle `response.completed` / `response.failed` / `stream_interrupted`
- [ ] Model list from `GET /v1/models` with `visibility` filter
- [ ] Session status reporting
- [ ] Cancel generation (abort HTTP connection)
- [ ] Token estimation for usage metrics
- [ ] Never send OAuth tokens to Core

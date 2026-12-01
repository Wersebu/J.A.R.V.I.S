# llama.cpp routing failure 555198e6: owner replay and diagnosis

Incident: 2026-11-30 22:20:21, request `555198e6-01d3-431d-8690-5755a131b3a8`, configuration
`e05258f9-4ba7-4594-9e24-1dd768cbb8fd`, model `gpt-oss-20b-vision-v2/gpt-oss-20b-VISION-v2-MXFP4.gguf`.
All three `orchestration__decide` calls ended with an in-stream HTTP 500:
`The model produced output that does not match the expected peg-native format`.

The captures contain the full private request (user message, conversation, integration state).
Keep them on the server, readable only by the service owner. **Never commit or upload them.**
Everything below runs on the production host. `PORT` is the llama-server port (example config: `8082`).

## 1. Identify what is really running

```bash
llama-server --version                       # build number / commit
curl -s http://127.0.0.1:PORT/props | jq '{build_info, model_path, n_ctx: .default_generation_settings.n_ctx, chat_template_caps}'
curl -s http://127.0.0.1:PORT/props | jq -r '.chat_template' > /tmp/active_template.jinja
diff /tmp/active_template.jinja /mnt/dysk8tb/llamacpp-models/gpt-oss-20b-vision-v2/chat_template.jinja && echo "custom template active"
ps -o args= -C llama-server                  # confirm --jinja, --chat-template-file, --reasoning-format, -ctk/-ctv
```

Record: build, whether the **custom** Vision-V2 template or the built-in GPT-OSS template is active,
and the `--reasoning-format` value. The PEG-native parser checks model output against the tool-call
syntax that llama.cpp expects for the detected template family. A fine-tuned or custom template that
renders tool calls or channels differently (recipient `to=functions.x` vs `to=x`, missing
`<|constrain|>json`, tool call emitted on the `final` channel) produces exactly this error.

## 2. Does the template keep Core's later system messages?

```bash
curl -s http://127.0.0.1:PORT/apply-template -H 'Content-Type: application/json' -d '{"messages":[
 {"role":"system","content":"PROBE_LEADING"},{"role":"user","content":"PROBE_USER"},{"role":"system","content":"PROBE_LATER"}]}' | jq -r .prompt
```

If `PROBE_LATER` is missing, the template drops non-leading system messages. Core now probes this itself
(`LLAMA_TEMPLATE_PROBE ... laterSystemMessages=DROPPED|RENDERED|UNKNOWN`) and adapts: leading system
messages are merged, later ones are delivered as attributed Core-instruction user turns.

## 3. Replay a captured request

```bash
CAP=/opt/jarvis/data/llama-debug/llama-error-ed3daf71-437d-4743-904a-daa47601578e.json
jq '.correlation, .safeError' "$CAP"
# a) exact replay (expect the same 500 if the problem is deterministic)
jq '.request | .stream=true' "$CAP" | curl -sN http://127.0.0.1:PORT/v1/chat/completions -H 'Content-Type: application/json' -d @- | tail -n 5
# b) see the raw generated text that the parser rejected: same request, no tools, not streamed
jq '.request | del(.tools) | .stream=false' "$CAP" | curl -s http://127.0.0.1:PORT/v1/chat/completions -H 'Content-Type: application/json' -d @- | jq '.choices[0].message'
# c) raw completion text including Harmony channel tokens (shows the exact recipient/format the model emits)
PROMPT=$(jq '.request | {messages, tools}' "$CAP" | curl -s http://127.0.0.1:PORT/apply-template -H 'Content-Type: application/json' -d @- | jq -r .prompt)
jq -n --arg p "$PROMPT" '{prompt:$p, n_predict:1024, temperature:0}' | curl -s http://127.0.0.1:PORT/completion -H 'Content-Type: application/json' -d @- | jq -r .content
# d) JSON_SCHEMA mode (what Core tries second): the decide tool's parameter schema as response_format
jq '.request | .response_format={"type":"json_schema","json_schema":{"name":"response","strict":true,"schema":(.tools[] | select(.function.name=="orchestration__decide") | .function.parameters)}} | del(.tools) | .stream=false' "$CAP" \
  | curl -s http://127.0.0.1:PORT/v1/chat/completions -H 'Content-Type: application/json' -d @- | jq '.choices[0].message.content, .error'
```

Interpretation:
* (b)/(c) produce a well-formed decision but on another channel or with a different recipient → template /
  parser mismatch. Fix by starting llama-server with the built-in GPT-OSS template (remove
  `--chat-template-file`) or a template whose tool-call rendering matches upstream GPT-OSS; verify with (a).
* (c) shows truncated JSON and `n_predict` reached → output reserve; check `SEMANTIC_DECISION_USAGE ... finishReason`.
* (a) passes on retry with identical input → nondeterministic model drift; Core's protocol negotiation covers it.

## 4. What Core does now (no operator action required for recovery)

* PEG/parse/tool/schema/template errors are typed (`GenerationProtocolFailure`, category `OUTPUT_PARSE_ERROR`,
  `TOOL_PROTOCOL_ERROR`, `SCHEMA_ERROR`, `CHAT_TEMPLATE_ERROR`) for both in-stream and HTTP-status errors.
* The router switches generation mode instead of repeating it: `NATIVE_TOOL → JSON_SCHEMA → PLAIN_JSON`
  (log `SEMANTIC_PROTOCOL_FAILURE ... nextMode=`), without spending content-repair attempts, and remembers
  the working mode per engine/model/configuration (`ROUTING_PROTOCOL_NEGOTIATED`). Every mode's output passes
  the same structural, catalog, authorization and grounding validation; nothing is executed from reasoning text.
* HTTP-status backend errors are now captured for replay like in-stream errors (`LLAMA_ERROR_CAPTURE`).
* If every mode fails, the turn reports an internal processing failure and keeps the authoritative capability
  observation, so it can no longer claim Calendar/weather/exchange are unavailable.

Workers still use native tool calls (they need real tool execution). If (a)–(c) show the template/parser
mismatch, fix the server template; workers on this model will otherwise fail the same way.

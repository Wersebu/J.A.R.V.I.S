# Live acceptance tests for Core

JUnit skips these 11 opt-in tests in a normal JDK 21 Maven run. A skip is not a failure or a verified live result. Enable one suite at a time, for example:

```bash
mvn -pl jarvis-ollama -am -Dtest=MultiEngineOllamaLiveTest \
  -Dsurefire.failIfNoSpecifiedTests=false -Djarvis.live.inference=true test
```

| Property (set to true) | Tests | Class |
|---|---:|---|
| jarvis.live.information | 1 | InformationToolsLiveTest (jarvis-tools) |
| jarvis.live.inference | 1 | MultiEngineOllamaLiveTest (jarvis-ollama) |
| jarvis.live.research | 2 | ResearchConversationOllamaLiveTest (jarvis-core) |
| jarvis.live.hotfix | 3 | SemanticBudgetOllamaLiveTest and CompanionIntelligenceOllamaLiveTest (jarvis-core) |
| jarvis.live.semantic | 1 | SemanticOrchestrationLiveTest (jarvis-core) |
| jarvis.live.research.e2e | 1 | RealResearchConversationTest (jarvis-core) |
| jarvis.live.ollama | 1 | AutonomousOllamaLiveTest (jarvis-core) |
| jarvis.audit.real | 1 | RealIngressAuditTest (jarvis-core) |

Model suites default to local Ollama at port 11434 with gpt-oss:20b. The real web research suite also needs SearXNG at port 8888. The live information suite uses Open-Meteo and NBP. Use isolated settings and storage for the real ingress scenario. Acceptance reports use the test helper's local output or a path set with `-Djarvis.test.report-directory=/absolute/path`; the separate SHARED checkout is not required for the fixed writers.

## Release gate for GPT-OSS Vision on llama.cpp

These 11 tests do not validate the community Vision model. On the target server, record the exact Core SHA, llama-server build, GGUF, matching Vision v2 projector and template. Use the existing activation script first in `baseline` mode to take a read-only snapshot; do not activate or switch the running server until the operator explicitly chooses to. Check separately:

1. Cold and warm runs: plain Polish answer, real content fragments (not just reasoning), exact structured routing and read-only tool round trip.
2. Left/right color probe followed by asking about the same image in the next turn. Confirm that the image is sent before the question and never serialized as text.
3. Core through Windows UI: inspect the two December calendar reads (explicit 2026 and omitted year), a standalone date follow-up within that conversation, and a multi-step plan whose steps close only after actual tool evidence.
4. Continuous operation: a long progressing stream, concurrent independent requests, explicit cancellation, and recovery after a runner process fault on a staging server. Record failures separately; the runner health monitor reports repeated health failures and does not guarantee automatic recovery or replay. Do not retry side-effecting tool calls without reconciling their state first.

Core's optional overall turn count, total active-task cap and native tool timeout default to zero (disabled). A physical model context/VRAM limit, admission/queue and no-progress/cancellation protections are not usage quotas. No test above asserts actual 24/7 uptime.

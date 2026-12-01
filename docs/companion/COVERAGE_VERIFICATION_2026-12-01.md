# Weryfikacja kompletności i rozmowa w trakcie pracy agentów (2026-12-01)

Incydent produkcyjny 2026-12-01 15:05:
- „podaj pogode na jutro w warszawie kurs horwackiej kuny euro oraz funta brytyjskiego i sprawdź kalendarz”
  → router utworzył tylko 3 zadania (pogoda, EUR+GBP, kalendarz); **kuna nigdy nie została zlecona**, a odpowiedź
  zbiorcza pominęła ją bez słowa.
- „7*8?” wysłane w trakcie pracy grupy → poprawnie DIRECT, ale generowanie odpowiedzi padło →
  użytkownik zobaczył „Cognitive pipeline failed”.

## Założenia (od użytkownika)
1. Gdy Jarvis uruchamia agentów, zawsze można z nim dalej rozmawiać.
2. Gdy agenci skończą, Jarvis najpierw weryfikuje, czy dane są poprawne i kompletne.
3. Jeśli kompletu nie ma, szuka przyczyny (np. kuna wycofana 1.01.2023, zastąpiona euro).

## 1. Rozmowa zawsze odpowiada — `ModelExecutionStage`
Ścieżka conversation-only (DIRECT/CONTROL) przy błędzie generowania (przepełnienie kontekstu slotu, pusta/ucięta
odpowiedź, błąd formatu, przeciążenie silnika):
1. próba z pełnym kontekstem,
2. jedna próba **kompaktowa** (krótka tożsamość, polityka, stan zadań ≤2400 znaków, 4 ostatnie tury po ≤300 znaków),
3. uczciwy komunikat (`internalFailureNotice`), nigdy wyjątek „Cognitive pipeline failed”.
Jeśli część odpowiedzi była już widoczna — zostaje, z dopiskiem, że została przerwana. Anulowanie nadal propaguje.
Log: `[CONVERSATION_REPLY_FAILED] requestId=… compact=… cause=…`.

## 2. Weryfikacja przed odpowiedzią — `CoverageVerifier` + `CompanionTasks.coverageSettled`
Gdy wszyscy agenci grupy są w stanie terminalnym, a synteza jeszcze nie powstała, koordynator:
- wywołuje `TaskResultDelivery.verifyCoverage` (bez narzędzi, tło, kompaktowe wejście: oryginalne pytanie,
  resolvedIntent, po ≤600 znaków wyniku na agenta) → JSON `items[] {item,status COVERED|MISSING|INVALID,reason}`
  + `followUps[]`,
- zawsze dokłada deterministyczne braki (agent nie-COMPLETED, walidacja źródeł odrzucona) — tylko do raportu (synteza musi je omówić); rundę wyjaśniającą zleca wyłącznie weryfikator modelowy, bo agent wykonał już własne ograniczone odzyskiwanie,
- zapisuje dokument `coverage-verification/<rootTaskId>` (`state` COMPLETE | FOLLOW_UP | GAPS_UNRESOLVED | SKIPPED).
Błąd weryfikatora = tylko kontrole deterministyczne (nigdy nie blokuje odpowiedzi).
Log: `COVERAGE_VERIFIED rootTaskId=… source=MODEL|DETERMINISTIC items=… gaps=… followUps=… state=…`.

## 3. Wyjaśnianie braków — jedna ograniczona runda
Dla każdego braku (max 3) w **tej samej grupie** startuje agent „Weryfikacja: <element>”
(dokument `coverage-followup/<taskId>`, krok planu, `expectedAgents+1` → panel w UI pokazuje N+1 agentów).
Cel: zdobyć element, a jeśli się nie da — ustalić ze źródłami DLACZEGO (wycofany, zastąpiony, przemianowany, literówka…)
i co go zastąpiło. Narzędzia: `web__search_web`, `web__read_web_page`, output/taskplan/presentation + narzędzia
powiązanego agenta (bez `companion__submit`). Runda jest jedna — po niej synteza rusza niezależnie od wyniku.
Bez rundy: anulowanie przez użytkownika, braki autoryzacji/uprawnień (przyczyna znana), brak Main Conversation Agent.

## 4. Synteza — `SYNTHESIS_POLICY`
Koperta dowodów zawiera `coverage` (raport weryfikacji), a wyniki agentów wyjaśniających mają `purpose: GAP_INVESTIGATION`.
Polityka wymaga odniesienia się do KAŻDEGO żądanego elementu; brak = naturalne wyjaśnienie przyczyny z daty/źródła
ustalonego przez agenta wyjaśniającego, albo jasne „nie udało się pobrać”. Nigdy ciche pominięcie.

## Kontrakt / Windows
Bez nowych typów zdarzeń. Agent wyjaśniający to zwykły worker grupy (`task.created`, `agent.tool.*`, plan step).
Na czas weryfikacji `aggregationState` pozostaje `WAITING`.

## Testy
- `jarvis-memory`: `ConversationDuringDelegationTest` (kompaktowa ponowna próba, komunikat zamiast błędu, anulowanie).
- `jarvis-api`: `CoverageVerificationTest` (parsowanie werdyktu, braki deterministyczne, autoryzacja bez rundy,
  limit 3, scenariusz kuny end-to-end w `CompanionTasks`: 3 agentów → weryfikacja → 4. agent → jedna synteza z `coverage`).

## 5. Routing — incydent 15:28 / 15:31 (logi produkcyjne)
- 15:28: walidator nazw odrzucił „British pound” (tłumaczenie „funta brytyjskiego”) dwa razy → 2 z 3 prób zużyte na fałszywy alarm.
  Naprawa: `DeliverableValidator.present` akceptuje wspólny 4-literowy rdzeń po ujednoliceniu pisowni PL/EN
  (y/j→i, w→v, sz→sh, cz→ch) dla słów ≥5 liter („British”/„brytyjskiego”, „Warsaw”/„warszawie”); wymyślona marka
  („Volkswagen”) nadal wykrywana. Jednorazowe podpowiedzi (encje, nazwy, pominięte identyfikatory) rzucają
  `SemanticOrchestrator.Reconsider` i **nie zużywają** limitu 3 prób naprawy treści.
- 15:31: NATIVE_TOOL padł na `peg-native OUTPUT_PARSE_ERROR`, Core przełączył na JSON_SCHEMA, którego konfiguracja nie
  deklaruje (`CAPABILITY_REQUIRED: STRUCTURED_OUTPUT`) i spalił na nim wszystkie 3 próby bez wywołania modelu; PLAIN_JSON
  nigdy nie był użyty. Naprawa: `nextMode` pomija JSON_SCHEMA bez zadeklarowanego STRUCTURED_OUTPUT, a
  `CAPABILITY_REQUIRED` jest traktowane jak awaria trybu (natychmiastowe przejście do następnego), nie jak próba treści.
- Testy: `RoutingProtocolRecoveryTest` (+4: sekwencja 15:28, 15:31, odmowa capability, podpowiedzi nie zużywają prób).

## 6. Incydent 15:45 (logi produkcyjne)
- Kuna znów pominięta przez router; weryfikator jej nie wykrył, bo dostawał `resolvedIntent` routera („euro and GBP”)
  i traktował go jak listę żądanych elementów. Teraz wejście nazywa go `routerInterpretation` („może pomijać elementy”),
  a polityka każe wyliczać elementy słowo po słowie z ORIGINAL_REQUEST. `SYNTHESIS_POLICY`: `coverage` ma pierwszeństwo
  przed `resolvedIntent`. Log `COVERAGE_VERIFIED` zawiera `verdict="element=STATUS; …"`.
- Agent pogody pobrał dane poprawnie, ale walidacja dała `ENTITY_MISMATCH [euro, british]`: brakujące `entities` były
  wyprowadzane z `currentIntent` CAŁEGO żądania. Teraz przy wielu deliverables — tylko z celu danego deliverable.
- Testy: `CoverageVerificationTest.routerInterpretationIsNeverPresentedAsTheRequestedItemList`,
  `RoutingProtocolRecoveryTest.derivedEntitiesComeFromTheDeliverableNotFromSiblingDeliverables`.

## 7. Limity treści skalowane rozmiarem slotu
`ModelContextBudget.scaled(baseline, InferenceControl)` = baseline × (kontekst na żądanie / 8192), nigdy poniżej baseline.
Stosowane do: treści wyniku narzędzia/strony (2500 znaków) i list (15) w `NativeToolLoopService.compactData`,
dowodów w syntezie (12000 znaków na grupę) i fragmentów w weryfikacji kompletności (600 na agenta).
Przy obecnych 24576/3 nic się nie zmienia; po zwiększeniu `--ctx-size` limity rosną proporcjonalnie.
Rzeczywista kontrola budżetu tokenów (`CONTEXT_BUDGET_EXCEEDED`) nadal chroni każde żądanie.

## 8. Kursy archiwalne i atrapy (16:30)
- NBP nadal zwraca ostatni kurs HRK (2022-12-30). `ExchangeRateTool`: `effectiveDate` starszy niż 14 dni →
  `rateStatus=NO_LONGER_PUBLISHED`, `ageDays`, `guidance` (wartość historyczna, ustal przyczynę). Weryfikator: taka wartość
  pokazana jako bieżąca = INVALID. Synteza: każda wartość z własną datą; zakaz wierszy-atrap („kolejne 9 … ta sama struktura”).

## 9. „Zawsze pytaj” przed podaniem wyników (zasada użytkownika 2026-12-01)
`jarvis.companion.results.ask-before-delivery` (domyślnie **true**):
1. Po zakończeniu grupy koordynator weryfikuje i przygotowuje pełną odpowiedź **bez strumieniowania**
   (brak `assistant.message.delta` / `generation.started|finished`), zapisuje ją jako `task-synthesis`.
2. Do rozmowy trafia krótka oferta: `assistant.message.created` z `kind=AGGREGATE_OFFER`, `requestId=task-offer/<groupId>`,
   np. „Wyniki są gotowe (kurs EUR, kalendarz). Pokazać je teraz?”; dokument `pending-results/<conversationId>/<rootTaskId>`.
   `aggregationState` grupy = `PREPARED`.
3. Odpowiedź użytkownika: krótka zgoda („tak”, „pokaż”, „ok, dawaj”) gdy ostatnia wiadomość asystenta to oferta, albo
   jawna prośba w dowolnym momencie („pokaż wyniki”, „podaj te dane”) → `AutonomousOrchestrationStage` odbiera wyniki
   (`claimPendingResults`) i są one **odpowiedzią tej tury** (bez ponownego generowania, bez drugiej wiadomości).
   `aggregationState` = `DELIVERED`. Każda inna wiadomość idzie normalnym routingiem (nowe pytanie nie jest połykane).
Logi: `RESULTS_OFFERED`, `RESULTS_RELEASED`. Testy: `AskBeforeDeliveryTest`, `ResultsRequestTest`.
Testy akceptacyjne `jarvis-core` przypinają tryb natychmiastowy (`=false`), który nadal jest wspierany.

**Windows:** `AGGREGATE_OFFER` wyświetlać jak zwykłą wiadomość asystenta (bez komponentów prezentacji); pełne wyniki
przychodzą jako zwykła odpowiedź tury `/ws/jarvis` (streaming ANSWER_TOKEN). Panel grupy: `PREPARED` = „gotowe, czeka”.

# P0 — produkcyjna aktywacja llama.cpp, 2026-11-28

## Status i znalezione przyczyny

Brak dostępu do wskazanego Ubuntu i jego GPU z tej sesji. Aktywacja produkcyjna i jej 15 punktów akceptacji pozostają **NOT_VERIFIED**. Wyniki ręcznego uruchomienia podane przez użytkownika są odrębnym dowodem użytkownika, nie wynikiem tego audytu. Nie wdrażano ani nie zmieniano danych serwera.

Potwierdzone w kodzie problemy:

- Profil `gpuBudgetMiB=0` jest odrzucany już przed unload działającej Ollamy i celowo nieaktywowalny dla `gpuLayers=99`. Nie zastąpiono go wymyśloną liczbą. Skrypt tworzy gotowy JSON dopiero z rzeczywistego pomiaru.
- Walidacja dopisywała `cpuThreads=8`, `batchSize=512`, `microBatchSize=128`, choć komenda ręczna ich nie podawała. Teraz są opcjonalne; pominięte nie trafiają do procesu. Sampler pozostaje domyślnym samplerem backendu.
- Manager ukrywał przyczynę pod `ENGINE_SWITCH_FAILED`. Teraz zachowuje istniejące szczegółowe kody; nieudany rollback zwraca `ROLLBACK_FAILED` i obie przyczyny, a admission pozostaje zamknięte.
- Rollback ignorował wynik `ActiveModelService.switchTo`; sprawdza go i ponownie weryfikuje model przy odtwarzaniu llama.
- Odczyt `/api/ps` bez modeli może wyprzedzać zwolnienie VRAM w sterowniku. Po wyładowaniu Ollamy manager przez maksymalnie 10 sekund ponownie mierzy niewystarczającą wolną pamięć, zachowując budżet i rezerwę 2048 MiB. Nie czeka, gdy budżet nie jest zatwierdzony.
- Health wymaga teraz HTTP 200 **i** `status=ok`. Odmienny alias wolno zaakceptować tylko przy dokładnym kanonicznym `model_path`/`model` z `/props`; nigdy na podstawie pierwszej pozycji ani samej nazwy pliku.
- Odczyt `/slots` ogranicza kontekst rzeczywistym `n_ctx`; `/props` pozostaje fallbackiem. Kolejka przełączeń ma limit oczekiwania 30 s; lease także 30 s. Uruchomienie respektuje `timeoutSeconds`.
- Proces pracuje w katalogu modelu. `GET /api/v1/inference/logs` (ADMIN) zawiera trwały wpis argumentów JSON, PID ostatniego uruchomionego procesu i ostatnie 200 linii, z redakcją typowych tokenów/kluczy.

Nie można wskazać jednej rzeczywistej przyczyny awarii z Ubuntu bez odpowiedzi HTTP i logu procesu. W szczególności nie twierdzimy, że tam wystąpił błąd aliasu lub opóźnione zwolnienie GPU.

## Konfiguracja tej instalacji

Pliki do ręcznego przekazania operatorowi: nowy JAR, `config/llamacpp-production.example.yml`, `config/llamacpp-production-selection.json`, `scripts/llamacpp-production-activation.py`. Standardowa biblioteka Python 3 wystarcza. Globalnych domyślnych ustawień innych instalacji nie zmieniono.

Istniejąca konfiguracja usługi Core musi ładować:

```yaml
jarvis:
  inference:
    engines:
      executable: /opt/jarvis/engines/llamacpp/current/bin/llama-server
      model-directory: /mnt/dysk8tb/llamacpp-models
      port: 8082
      managed-process: true
      configuration-file: /opt/jarvis/config/inference-engine.json
```

Można dołączyć dostarczony YAML do istniejącej konfiguracji Spring przez `--spring.config.additional-location=optional:file:/opt/jarvis/config/llamacpp-production.example.yml`; **sam plik leżący na dysku nie jest automatycznie wczytywany**. Nie zmieniać pozostałych argumentów/usługi. Core ma być jedynym właścicielem procesu po zakończeniu pomiaru; nie uruchamiać dodatkowego systemd llama-server na 8082.

Profil zawiera żądane 24576/3/2048, GPU99, cache q8_0, FA on, reasoning on/low, jinja/mmap true, timeout180, właściwe mmproj/template i deklaracje VISION/TOOLS/REASONING. Brak OCR/STRUCTURED_OUTPUT i dodatkowego batch/samplera. Ścieżki względne odnoszą się do **model-directory**, nie do katalogu modelu. Walidacja nadal wymaga plików wewnątrz tego katalogu oraz prawidłowego GGUF.

## Jednorazowy pomiar — operator, okno serwisowe

Poniższe polecenia wykonuje operator na Ubuntu, jako użytkownik usługi z prawem do GPU i plików. Zatrzymać napływ nowych żądań/UI i zadania w tle na czas pomiaru. Nie mierzyć równocześnie z pracą agentów. Zachować normalne usługi Voice, których pamięć ma być uwzględniona; lista ich procesów i zajętość zostaną zapisana. Szczytowe obciążenie nieużytej w próbie usługi Voice pozostaje NOT_VERIFIED.

```bash
cd /opt/jarvis
umask 077
read -rsp 'ADMIN bearer token: ' JARVIS_ACTIVATION_TOKEN; printf '\n'
printf '%s' "$JARVIS_ACTIVATION_TOKEN" > activation-admin.token
unset JARVIS_ACTIVATION_TOKEN

python3 scripts/llamacpp-production-activation.py prepare-measurement \
  --token-file activation-admin.token --baseline activation-baseline.json
```

Ten jawny tryb sprawdza aktywną Ollamę/READY i brak zajętych zadań, wyładowuje rezydentne modele **przez API Ollamy** (bez usuwania plików), czeka na pusty `/api/ps`, zapisuje bazowe GPU. Nie zmienia wyboru Core. Token nie jest argumentem procesu, logiem ani częścią JSON dowodowego. API lokalnej Ollamy w tej instalacji: 11434; jeśli instalacja używa innego portu lub autoryzacji, procedura musi zostać dostosowana przed wykonaniem, nie omijać błędów.

Sprawdzić, że 8082 jest wolny: `ss -ltnp 'sport = :8082'`. Nie zabijać nieznanego procesu. Następnie jedna znana konfiguracja, bez eksperymentowania parametrami:

```bash
cd /mnt/dysk8tb/llamacpp-models/gpt-oss-20b-vision-v2
/opt/jarvis/engines/llamacpp/current/bin/llama-server \
  -m gpt-oss-20b-VISION-v2-MXFP4.gguf \
  --mmproj mmproj-gpt-oss-20b-VISION-v2-f16.gguf \
  --jinja --chat-template-file chat_template.jinja \
  --reasoning on --reasoning-effort low \
  -ngl 99 -fa on -ctk q8_0 -ctv q8_0 -c 24576 -np 3 \
  --host 127.0.0.1 --port 8082 > /opt/jarvis/activation-manual-llama.log 2>&1 &
LLAMA_PID=$!
cd /opt/jarvis
python3 scripts/llamacpp-production-activation.py measure \
  --pid "$LLAMA_PID" --profile config/llamacpp-production-selection.json \
  --baseline activation-baseline.json --ready-profile llamacpp-production-ready.json \
  --output activation-evidence.json
```

Skrypt sprawdza `/proc/PID/exe`, ścieżki i parametry rzeczywiście uruchomionego procesu; czeka do 180 s na health. Weryfikuje 3×8192 przez `/slots` lub jednoznaczne per-slot `/props`. Uruchamia prawdziwy streaming z reasoning (do dowodów trafia liczba znaków reasoning, nie tekst), Tool Calling i roundtrip z zachowanym call ID, test kolorów wygenerowanego PNG oraz trzy równoległe zapytania. Nie testuje OCR ani structured output.

W trakcie próby próbuje mierzyć GPU co 250 ms (wywołania `nvidia-smi` mogą trwać dłużej). `gpuBudgetMiB` to maksimum obserwowanego przydziału tego PID i wzrostu zużycia GPU względem baseline; nie jest szacunkiem z rozmiaru pliku. Jeśli pomiar jest niepełny, proces nie korzysta z GPU albo zmierzony budżet + **niezmieniona rezerwa 2048 MiB** nie mieści się w bazowej wolnej pamięci, gotowy profil nie powstaje. Nie zaniżać wyniku ani nie wyłączać walidacji; raport pokazuje ograniczenie zasobów.

Po sukcesie powstaje `llamacpp-production-ready.json` z liczbą całkowitą VRAM oraz `activation-evidence.json` z próbkami i SHA256 profilu. Nie edytować gotowego profilu po pomiarze. Nie traktować go jako uniwersalnego pomiaru wszystkich przyszłych obciążeń/modeli.

Zatrzymać **wyłącznie własny proces uruchomiony powyżej**, po sprawdzeniu powodzenia pomiaru:

```bash
kill -- "$LLAMA_PID"
wait "$LLAMA_PID" || true
```

Jeśli pomiar zakończy się błędem, jego log pozostaje; operator również kończy tylko swój proces. Skrypt nigdy nie wysyła sygnałów ani nie adoptuje obcego llama-server.

## Zapis profilu i aktywacja przez istniejące API

```bash
cd /opt/jarvis
python3 scripts/llamacpp-production-activation.py activate \
  --token-file activation-admin.token --profile llamacpp-production-ready.json \
  --output activation-evidence.json
```

Tryb weryfikuje SHA256 zmierzonego profilu, aktywną Ollamę/READY i wolny port8082. Wywołuje **PUT `/api/v1/inference/configuration`** z niezmienionym JSON profilu. To istniejący mechanizm aktywacji i zapisu per-model; nie zapisuje bezpośrednio `inference-engine.json.models.json` i nie dodaje endpointu dla nieaktywnego profilu. Catalog może pokazywać REQUIRED aż do pierwszej udanej aktywacji, potem SAVED.

Manager uzyskuje exclusive lease, wyładowuje Ollamę i sprawdza VRAM, startuje własny proces, sprawdza health/model/slots, zapisuje konfigurację/profil i otwiera aktywnego providera. Przy błędzie wykonuje rollback, zachowując przyczynę w odpowiedzi HTTP409 `{code,message}` i zdarzeniach stanu. Po preflight nie ponawiać automatycznie identycznej konfiguracji ani generacji.

Po aktywacji skrypt ponownie testuje backend, sprawdza przydział GPU PID zarządzanego przez Core z `/logs` i rzeczywistą odpowiedź Cognitive Pipeline na pytanie o tożsamość. Potem wykonuje powrót do zapisanej Ollamy i ponowną aktywację llama z `parameters:{}`, sprawdzając odtworzenie całego profilu. Pozostawia aktywne llama.cpp. Wynik: `activation-evidence-activate.json`; błędy: `activation-evidence-failure.json`. Skrypt nie udaje, że po błędzie wykonał resztę scenariuszy.

## Restart i brak niezamierzonych generacji Ollamy

Operator restartuje **Core istniejącą procedurą wdrożeniową**, bez kasowania plików konfiguracji/profili. Następnie:

```bash
cd /opt/jarvis
python3 scripts/llamacpp-production-activation.py check \
  --token-file activation-admin.token --profile llamacpp-production-ready.json \
  --output activation-evidence.json
```

`check` wymaga nowego `serverInstanceId` względem activate i identycznej ostatniej zapisanej Selection (w tym configurationId/parametry). Powtarza testy aktualnego backendu i tożsamości. Wynik: `activation-evidence-check.json`.

Oddzielnie operator sprawdza istniejący journal Core w przedziale od llama READY do rozpoczęcia świadomego powrotu do Ollamy: nie może być generacji `OllamaProvider`/`OLLAMA_NATIVE_CATALOG` z głównego agenta, moderacji, tytułów ani pamięci. Odczyt katalogu/health i świadome wyładowanie/przełączenie nie są generacją. Bez skorelowanego logu ten punkt pozostaje NOT_VERIFIED; sam tekst odpowiedzi nie dowodzi providera. Nie wyłączać zabezpieczenia STALE_CONFIGURATION.

## Macierz produkcyjna — do uzupełnienia z dowodów operatora

| # | Wymaganie | Status w tej sesji / dowód do uzyskania |
|---|---|---|
| 1 | Ollama aktywna | NOT_VERIFIED na Ubuntu; prepare/activate zapisują before.selection |
| 2 | Gotowy profil | NOT_VERIFIED do pomiaru; measure tworzy zmierzony JSON i hash |
| 3 | Przełączenie llama | NOT_VERIFIED; activation + active.READY |
| 4 | Rzeczywiste GPU | NOT_VERIFIED; samples PID pomiaru i activeGpu PID Core |
| 5 | Health ok | NOT_VERIFIED; jawna walidacja /health w backend_tests |
| 6 | 3×8192 | NOT_VERIFIED; limits props/slots, bez zgadywania |
| 7 | Powitanie | NOT_VERIFIED; operator dodatkowo wysyła „Siemanko” w zwykłym czacie po READY |
| 8 | Osobowość | NOT_VERIFIED; rzeczywista odpowiedź /api/v1/chat, coreIdentity |
| 9 | Streaming/reasoning | NOT_VERIFIED; backendTests i sprawdzenie strumienia Core w kliencie |
| 10 | Narzędzia | NOT_VERIFIED; backendTests roundtrip + operator prosty lookup w Core |
| 11 | Vision | NOT_VERIFIED; backendTests znanego PNG + operator załącznik w Core |
| 12 | Powrót do Ollamy | NOT_VERIFIED; returnedToOllama |
| 13 | Ponowne llama z profilu | NOT_VERIFIED; reactivatedSavedProfile |
| 14 | Restart | NOT_VERIFIED; check po świadomym restarcie Core, nowa instancja/ten sam Selection |
| 15 | Brak obcych generacji Ollamy | NOT_VERIFIED; skorelowany journal + testy pinned/gate w regresji |

Backend acceptance nie zastępuje akceptacji strumienia/narzędzi/obrazu przez cały Cognitive Pipeline. Wszystkie brakujące kroki wykonuje operator i dołącza dowody; skrypt celowo nie deklaruje pełnej produkcyjnej akceptacji.

## Diagnostyka dla Claude'a

Bez zmian Windows UI i bez zmiany kształtu DTO. `/logs` pozostaje ADMIN listą stringów; nowe prefiksy `LLAMA_PROCESS_ARGS:` i `LLAMA_PROCESS_PID:`. Proces nie dostaje sekretów jako flag profilu. `/configuration` nadal przyjmuje prawdziwe JSON boolean/number; string `"true"` lub `"99"` jest błędem, nie jest konwertowany po cichu. Enumy są case-sensitive (`on`, `low`, `q8_0`).

UI musi zachować szczegółowy `code` z HTTP409, np. PORT_IN_USE, MODEL_LOAD_TIMEOUT, MODEL_READINESS_MISMATCH, INSUFFICIENT_OR_UNVERIFIED_VRAM (istniejąca nazwa), INVALID_PARAMETER. `ROLLBACK_FAILED` oznacza brak bezpiecznie odtworzonego aktywnego silnika; szczegóły zawierają również oryginalny błąd. Błąd aktywacji po skutecznym rollbacku nie oznacza sukcesu operacji nawet wtedy, gdy globalny stan wrócił do READY starego silnika.

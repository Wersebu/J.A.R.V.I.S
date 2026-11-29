# Dynamic Resource Management — audyt Core

Data: 2026-11-29. Zakres: produkcyjne `src/main` wszystkich modułów `SERVER/jarvis-*`; bez kopii `HEAD`, archiwów, Windows UI i wyników kompilacji.

## Zasada wykonania

Liczba wykonanych iteracji nie jest dowodem wyczerpania zasobów. Native i legacy runtime rozszerzają porcję pracy przy nowych udanych operacjach; kończą po wyniku, anulowaniu, rzeczywistym błędzie, braku postępu albo nieobsługiwalnym braku pamięci. Parametry `max-calls-*` są porcją planowania, a nie absolutnym limitem postępującego zadania w trybie adaptacyjnym. Wciąż obowiązują walidacja argumentów, autoryzacja, potwierdzenia operacji, idempotencja i zakaz automatycznego replay skutków ubocznych.

## Zweryfikowane ograniczenia i decyzje

| Lokalizacja / ograniczenie przed zmianą | Uzasadnienie | Mechanizm / stan |
|---|---|---|
| NativeToolLoopService: 8/15/60 wywołań, absolutnie 400 tur | Dawna ochrona przed pętlą | Usunięty absolutny pułap; rozszerzanie porcji przy postępie, również odczytach; opcjonalny `execution.max-turns` |
| Native: rozszerzenie wymagało mutacji plików | Ochrona przed bezproduktywnymi odczytami | Nowy dowód odczytu też stanowi postęp; duplikaty i ReadProgressGuard pozostają |
| Legacy DefaultToolCallingRuntime: skończona liczba wywołań | Ochrona przed zapętleniem | Rozszerzenie po nowym wyniku; licznik stagnacji i anulowanie |
| Native: powtarzanie tej samej operacji 5 razy | Wykrywanie przeformułowywanych błędnych wywołań | Reset na nowym udanym wyniku, zamiast blokowania wielu różnych dokumentów |
| CompanionTasks: domyślny czas 120 s, max 3600 s | Porządkowanie kolejki | Omitted/null/0: bez terminu; dodatni termin użytkownika pozostaje, także po restarcie |
| Coordinator orchestration: 3600 s | Stary termin koordynatora | Brak domyślnego terminu |
| CompanionTasks: 128 aktywnych, 32 agentów w zgłoszeniu | Ochrona pamięci | Admission według heap i RAM; opcjonalny `max-active-tasks`; kolejka wykonawcza pozostaje |
| CompanionTasks: 1024 właścicieli, 1000 zapisanych zadań | Ochrona map w pamięci | Usunięte progi licznikowe i usuwanie starych wyników po liczbie; retencja czasowa nadal konfigurowalna |
| TaskPlanService: 40 kroków i 400 znaków celu/notatki | Mały prompt | Pełny plan zachowany na dysku; bez obcinania; zapis przez plik tymczasowy i podmianę |
| DynamicPlanService: 100 kroków | Rozmiar dokumentu planu/UI | Usunięto; kontrola rewizji, własności i dowodów pozostała |
| SubagentTool: raport 8000 znaków | Mały kontekst rodzica | Pełny raport; rodzic korzysta z kompresji wyniku z odnośnikiem do archiwum |
| SubagentTool: zakaz zagnieżdżonego helpera | Ochrona stosu i rekurencyjnych pętli | Zachowany; nie ogranicza kolejnych zadań ani tur istniejącego agenta |
| Native: maksymalnie 3 kontynuacje odpowiedzi | Ochrona przed generowaniem bez końca | Kolejne fragmenty bez liczbowego limitu; zatrzymanie na pustym/powtórzonym fragmencie, anulowaniu lub pamięci |
| Native: kontynuacje tylko w Companion task | Pierwotna implementacja delivery | Dostępne również w zwykłym native runtime; brak limitu łącznej długości odpowiedzi w tej ścieżce |
| VisibleModelStream: obcięta odpowiedź rozmowy/syntezy kończyła się błędem | Walidacja pojedynczej koperty JSON | Kontynuacja kolejnych poprawnie odczytanych fragmentów DIRECT; zachowanie kanału tekstu i zakazu ujawniania argumentów narzędzi. Synteza Companion używa tej samej kontynuacji |
| SemanticOrchestrator / dodatkowi helperzy: 32 agenty; 16 scope tools/dependencies | Dawny rozmiar planu | Usunięto limity licznikowe; nadal wymagane poprawne DAG, znane dozwolone narzędzia i kontrola głębokości |
| DynamicPlanService: czas równej precyzji przy retry kroku | Chronologia dowodu | Znaczniki czasu uporządkowane monotonicznie, także z uwzględnieniem odtworzonego planu; stary dowód nie staje się świeży wskutek równego czasu |
| ConversationHistoryProperties: 30 wiadomości / 30000 znaków | Mały kontekst | Domyślnie 0, czyli bez arbitralnego okna; ConversationContextStage dobiera materiał do kontekstu modelu; pełna historia pozostaje w Memory Engine |
| ResearchEngine: 8 kroków, 3 wyszukiwania, 5 dokumentów, 30000 znaków i 180 s | Dawne budżety badania | W trybie adaptacyjnym nie kończą badania; stagnacja, powtórzone działania, pamięć i opcjonalny limit tur |
| Research: 10000 znaków na odczyt i 10 wyników wyszukiwania | Rozmiar pojedynczej porcji | Zachowane porcje; READ_SECTION/start pozwala czytać kolejne fragmenty; nie limit całego badania |
| InferenceProfileRegistry: wejście agenta/planning/research 8192, coding 16384 | Logiczne profile | Domyślnie dostępne okno modelu/slotu minus output/protokół, również dla agentów Memory Engine i orchestration; jawne nadpisania użytkownika są respektowane |
| Profile: domyślny deadline inferencji 180/300 s | Ochrona pojedynczego wywołania | Domyślnie 0 poza generowaniem tytułu; jawne terminy profilu nadal działają |
| Model Gateway: domyślne 300000 ms oczekiwania | Timeout kolejki | Domyślnie bez terminu; jawny timeout/deadline i przerwanie respektowane |
| Gateway: concurrency i llama parallelSlots | Pojemność backendu/KV cache | Zachowane jako bezpieczna granica; admission reaguje na heap/RAM/VRAM i zajęte sloty; nigdy nie zwiększa równoległości na podstawie samego wolnego VRAM |
| Gateway: 128 oczekujących | Ochrona pamięci metadanych kolejki | Domyślnie 0: bez limitu liczbowego, admission według pamięci; dodatnia wartość jest opcjonalnym limitem operatora. Dla dużej skali docelowo trwały, stronicowany spool |
| ToolOutputStore: cache 300 wpisów | Ochrona heap | Zachowany cache; w produkcji pełne wyniki są w CompanionDocumentStore i odczytują się poza cache. Bez persistence archiwum ma ograniczoną żywotność |
| ContextBudget/ToolResultCompression: limity fragmentów i prób kompresji | Zmieszczenie żądania w realnym kontekście | Pełne źródła w archiwum, jawne odnośniki output__read/grep. Naprawiono ujemny rozmiar fragmentu checkpointu; zachowano ostatni fragment odpowiedzi jako kursor |
| llama.cpp: zakresy contextSize, parallelSlots, gpuLayers, maxOutputTokens, gpuBudgetMiB | Walidacja konfiguracji i znany kontrakt UI | Zachowane przed bezpieczną rekonfiguracją; nie są budżetem całego zadania. Docelowo schema z możliwości konkretnego modelu/backendu i pomiaru alokacji |
| InferenceEngineManager: zapas VRAM i RAM przed load | OOM i stabilność systemu | Zachowane bez osłabienia; brak automatycznego podawania zaniżonego budżetu |
| PcTool: max 900 s pojedynczego shell i pozostałe timeouty HTTP/MCP | Zawieszony proces/I/O | Zachowane limity pojedynczej operacji; nie deadline całego agenta. Docelowo uchwyty procesów, polling i idle watchdog |
| Vault/indexer: 4 MiB notatki; temporary workspace: bajty/pliki | OOM parsera i zużycie dysku | Zachowane zabezpieczenia wejścia; docelowo parsowanie strumieniowe, chunkowanie i pomiar pamięci/dysku |
| Retriever: top 10/50; Gmail/Calendar maxResults; event replay 512; krótkie tytuły | Ranking, paginacja lub prezentacja | Nie usuwać bez zmiany protokołu; stosować strony/zakresy i trwałe referencje zamiast utożsamiać z całością zbioru |

## Pełny inwentarz statyczny

`LIMIT_INVENTORY.csv` zawiera lokalizację, numer linii, wyrażenie, kategorię, uzasadnienie i propozycję adaptacji każdego dopasowania skanera (1924 kandydatów / 238 plików w początkowym przebiegu; liczba aktualizowana przez skrypt). To inwentarz kandydatów, nie dowód, że każde dopasowanie jest arbitralnym limitem: są tam również obliczenia fizycznego okna, stronicowanie, enumy i walidacja bezpieczeństwa. Uzasadnienia w CSV są oznaczone jako wnioskowane; powyższa tabela przedstawia decyzje zweryfikowane w kodzie. Skaner nie stanowi formalnego dowodu braku ograniczeń ukrytych w algorytmach lub zależnościach.

Odtworzenie: `python SERVER/scripts/audit_core_limits.py` z katalogu workspace. Skaner nie czyta danych użytkownika ani sekretów środowiska.

## Kontekst i trwała pamięć robocza

Przed usunięciem starszych tur Native zapisuje pełny modelowy stan wykonania w owner-scoped ToolOutputStore/CompanionDocumentStore. Checkpoint zachowuje oryginalne instrukcje, cel, fragmenty dowodów, referencję archiwum i ostatnie kompletne grupy tool-call/result; po kompakcji model może odczytać dowolny potrzebny fragment. Stan planu i rezultaty Companion są osobno utrwalane. Nowe okno nie oznacza nowego uprawnienia ani zgody na replay operacji. Nie da się bezpiecznie skompaktować instrukcji obowiązkowych większych od całego fizycznego okna: ta sytuacja nadal zgłasza jawny błąd.

To nie jest automatyczne odtworzenie procesu po dowolnej awarii: mutacje przerwane restartem pozostają nieretrywalne. Brak trwałego document store, błąd zapisu, rzeczywisty brak heap oraz nieredukowalny prompt nie są maskowane jako sukces.

## Oba backendy — weryfikacja możliwości

- **Ollama:** Core utrzymuje stałe fizyczne `num_ctx` między profilami. Zwiększenie okna zmienia wymaganą pamięć i może wymagać innego runnera; nie jest darmowym odzyskaniem kontekstu. Wymaga kontrolowanego przeładowania i admission. Publiczne API chat raportuje rzeczywiste `prompt_eval_count` i `eval_count` po wywołaniu; nie deklarujemy szacunku znakowego jako rzeczywistego tokenizera. Oficjalne źródła: [context length](https://docs.ollama.com/context-length), [chat API](https://docs.ollama.com/api/chat).
- **llama.cpp:** `--ctx-size` i `--parallel` konfigurują alokację procesu; Core sprawdza faktyczny kontekst per-slot. Bezpieczna zmiana wykorzystuje istniejącą bramę wyłącznego przełączenia i sprawdzenie pamięci, a nie samowolną zmianę aktywnego slotu. BackendTokenizer korzysta z `/apply-template` i `/tokenize` rezydentnego modelu przed końcową walidacją żądania. Tokeny definicji narzędzi i response_format są dodatkowo rezerwowane, ponieważ starsze apply-template mogą je ignorować. Dla obrazów/niedostępnych endpointów zostaje konserwatywny szacunek plus rezerwa. Źródło: [oficjalny server README](https://github.com/ggml-org/llama.cpp/blob/master/tools/server/README.md).
- Nie uruchamiano rzeczywistych modeli ani obciążenia VRAM na docelowym serwerze. Testy HTTP używają lokalnego backendu testowego. Nie włączono automatycznego zwiększania kontekstu w locie; kompakcja pozwala kontynuować przy istniejącej, zweryfikowanej alokacji.

## Konfiguracja i zgodność

`jarvis.execution.adaptive=true`, `max-turns=0`, `max-active-tasks=0`; dodatnie wartości dwóch ostatnich to świadome ograniczenia operatora. `jarvis.resources.minimum-free-ram-bytes` i `minimum-free-vram-bytes` dodają rezerwy admission. Niezależnie od ustawień zostaje 5% rezerwy heap, a dostępny pomiar całkowitego RAM daje 5% rezerwy hosta. Brak/stary pomiar nie spełnia jawnie wymaganej rezerwy. Po spadku zasobów kolejne inferencje czekają bez odbierania slotów aktywnej pracy; nowe zadania mogą dostać 429 przy braku pamięci na ich bezpieczne przyjęcie.

Companion REST/eventy i role pozostają kompatybilne. Schematy 1.6.0 rozszerzają akceptowane timeouty i plany. Stary klient wysyłający dodatni timeout nadal otrzymuje dokładnie ten termin. Równoległość task-concurrency i backendu jest konfiguracją operatora, nie liczbą dozwolonych operacji agenta. Windows UI nie było modyfikowane.

## Pozostałe granice i dalsza adaptacja

Nie jest to deklaracja wykonania bez jakichkolwiek granic: pozostają bezpieczne zakresy uruchamiania modeli, transportowe watchdogi, cache i strony wyników wskazane w tabeli/CSV. Pełna adaptacja tych elementów wymaga spool kolejki na dysk, strumieniowania parserów i modeli zużycia pamięci KV/weights dla konkretnego backendu. Obecna zmiana usuwa centralne limity pracy postępującego agenta i opisuje miejsca, których bezwarunkowe usunięcie naruszałoby OOM/kontrakt.

# Wyniki weryfikacji Remote Access & Security

Data: 2026-12-05. Środowisko wykonania: lokalny Windows, JDK 21.0.9. Ubuntu/GPU/produkcja nie były dostępne do kwalifikacji. Zestawienie liczb i skrótów logów znajduje się w `results/verification.json`; raporty HTTP/WS gotowego JAR w `results/packaged-lan.json` i `results/packaged-proxy.json`.

## Testy Java

Końcowy pełny `mvn -B -ntp verify`: **1429 testów, 1417 zaliczonych, 0 failures, 0 errors, 12 skipped**. Dodatkowy przebieg bezpieczeństwa z pakowaniem: 22 testy, bez błędów i pominięć. Skróty logów są w załączonym JSON. Pominięcia nie są zaliczeniami: **11 testów live** wymaga jawnego włączenia i usług, a **1 test POSIX permissions** jest pomijany na Windows.

Nowe regresje obejmują proxy/Origin/IPv6, login admission, rozmiar declared/chunked body, realny SQLite dla kont/grantów/revokacji i izolacji, domyślną odmowę narzędzia hosta mimo argumentów `role=ADMIN`, jednorazowe WS tickets, aktywną sesję WS po revokacji, OAuth state/owner/replay i cudzy SSE handoff. Testy nie wyłączają polityki dla produkcji. Istniejący fixture pipeline otrzymał jawnie utworzonego administratora `engine-test`, ponieważ jego testy wchodzą bezpośrednio poniżej HTTP authentication; testy odmowy używają odrębnych rzeczywistych kont/polityk.

Opt-in live: InformationToolsLiveTest (1), MultiEngineOllamaLiveTest (1), AutonomousOllamaLiveTest (1), CompanionIntelligenceOllamaLiveTest (1), RealIngressAuditTest (1), RealResearchConversationTest (1), ResearchConversationOllamaLiveTest (2), SemanticBudgetOllamaLiveTest (2), SemanticOrchestrationLiveTest (1). Flagi aktywujące są w źródłach tych klas; nie ustawiano ich bez wymaganych usług. LlamaErrorCaptureTest pomija jeden test `rw-------`/`rwx------` zależny od POSIX filesystem.

## Rzeczywisty proces i transport lokalny

Rozszerzony `scripts/smoke-production-jar.py` startuje **produkcyjny JAR**, prawdziwy Spring/Tomcat, SQLite i oba mechanizmy handshake, z oddzielnym katalogiem i loopback symulatorem Ollamy. Nie używa testowego launchera Core ani produkcyjnych kont. Próby LAN i remote mode mają osobne raporty.

Sprawdzenia obejmują bootstrap/login/401, auth REST/WS, nieprawidłowy Origin, odmowę Bearer w query, jednorazowy ticket, brak dostępu drugiego konta do rozmowy i administracji/inference, własną diagnostykę, logout, serwowanie UI oraz rzeczywisty restart procesu z zachowaniem historii i revokacji. Próba proxy podaje zaufane nagłówki po HTTP loopback: **nie jest rzeczywistym testem HTTPS/WSS, Nginx lub Cloudflare**. Ollama/model jest symulowany, bez GPU i bez potwierdzenia jakości Vision.

Pierwsze próby ujawniły przestarzały symulator bez digest modelu i sztywną wersję Companion 1.4.0; poprawiono fixture do wymaganych metadanych i deklarowanej wersji kontraktu Core. Test gotowego JAR ujawnił też błąd nowej kolejności autoryzacji anonimowego WS (500); poprawiono kod i dodano regresję z aktywną polityką, wymagając 401. Nie poluzowano asercji bezpieczeństwa.

## Walidatory i znane wyniki negatywne

- Core Companion schemas: 23 przykłady, wynik pozytywny po usunięciu niejawnej zależności walidatora od sibling checkoutu.
- Inference schemas: 14 poprawnych i 3 negatywne przykłady, dodatkowo granice slotów 1/2/16 i odrzucenie 17. Poprawiono nieaktualne założenie testowe, że 2 sloty są niedozwolone.
- Jawne porównanie `validate-companion-contract.py --shared-root ../SHARED`: **FAIL**, lokalny zmodyfikowany SHARED i dokument Core różnią się bajtowo. Nie nadpisano żadnego z dokumentów. Core ma własny walidator i osobny delta contract Windows; nie deklarujemy pełnej synchronizacji SHARED.
- Istniejący `scripts/companion/verify_chat_concurrency_web.py`: **FAIL**, fixture HTTP otrzymuje `orchestration__decide`, a oczekuje wyłącznie `web__search_web`, `web__read_web_page`, `output__read`; następnie nie zostaje spełniony warunek czterech generacji. Nie uznano go za dowód regresji serwera ani za zaliczony test równoległego researchu. Ten problem bazowego testu był również opisany w przeglądanym PR #1. Scenariusz wymaga aktualizacji symulatora do obecnego kontraktu orchestration.
- `deploy/remote/test_remote_release.py`: 4 testy walidacji konfiguracji, trybu disabled, odmowy wyjścia poza katalog wdrożenia i odmowy backupu podczas deaktywacji usługi. Sprawdzono składnię JavaScript przez `node --check` i kompilację skryptów Python. Nie wykonywano activate/rollback na `/opt/jarvis`.

## Macierz wymaganych 18 scenariuszy

| # | Scenariusz | Stan i granica dowodu |
|---|---|---|
| 1 | Login lokalny | Realny JAR/SQLite/HTTP — zaliczony. |
| 2 | Login zdalny | Zaliczona symulacja zaufanych proxy headers; realny TLS/Access — do wykonania. |
| 3 | Nieuwierzytelniony REST | Realny JAR zwraca 401. |
| 4 | Nieuwierzytelniony WS | Realny handshake zwraca 401, zły Origin 403; publiczne WSS — do wykonania. |
| 5 | Cudze rozmowy/pamięć | Realne oddzielne konta/SQLite i API rozmów, testy owner namespaces; cała produkcyjna powierzchnia pluginów — do kwalifikacji. |
| 6 | Cudze Google | Testy owner/provider i brak uprawnień testera; konta live — do wykonania. |
| 7 | Eskalacja | Testy odmowy zmiany roli/grantów i administracji przez USER. |
| 8 | Niedozwolone narzędzia | Bramka przed execute, test ignorowania modelowych `userId/role/permissions`. |
| 9 | PRIME | Polityka i sesje AI_TESTER w SQLite; VM/container/sekrety/egress — nie wdrożono. |
| 10 | Streaming przez proxy | Core/SSE/WS i wzory konfiguracji; rzeczywisty Nginx/Cloudflare — nie testowano. |
| 11 | Długie zadania | Pełne regresje symulowanego pipeline; brak realnego soak i długiego testu zdalnego. |
| 12 | Równoległe rozmowy LAN/WAN | Jednostkowe/integracyjne mechanizmy współbieżności; legacy E2E fixture ma FAIL; realny LAN/WAN — nie kwalifikowano. |
| 13 | Utrata połączenia/reconnect | Istniejące regresje ChatRunRegistry/Companion/bridge; realna awaria sieci i pełny research replay — do wykonania. |
| 14 | Logout/revokacja | Realny REST/WS po logout i test zamknięcia aktywnego socketu przez guard. |
| 15 | Restart | Realny restart procesu w smoke z SQLite, historia i status sesji zachowane; awaria/efekty autonomicznych zadań — do wykonania. |
| 16 | Obrazy/załączniki | Pełne regresje workspace/obrazów oraz HTTP upload w smoke; faktyczne rozpoznanie obrazu przez model — nie testowano. |
| 17 | Ollama/llama.cpp | Testy adapterów i protokołów/symulatory; realne silniki, GGUF, CUDA i GPU — nie uruchomiono. |
| 18 | Regresje Companion | Pełny Maven verify pozytywny; ujemny legacy concurrency fixture i różnica SHARED jawnie zachowane. |

Nie dodano limitów dziennych tokenów, wiadomości ani liczby kroków aktywnie postępującego planu. Nowe limity dotyczą login admission, jednocześnie otwartych połączeń, wejścia HTTP/WS i krótkotrwałych handoffów. Nie ma wyniku potwierdzającego 24/7 ani gotowość do publicznego wdrożenia.

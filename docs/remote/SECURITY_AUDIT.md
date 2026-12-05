# Audyt bezpieczeństwa — dostęp zdalny

Data: 2026-12-05. Decyzja: **bez zgody na publiczne uruchomienie**. Ten raport dokumentuje przegląd kodu i wykonane poprawki; nie zastępuje niezależnego audytu, analizy zależności ani testów infrastruktury docelowej.

## Zakres i baza

Branch `feature/remote-access-security` powstał z pobranego `origin/feature/companion-core`. Lokalny branch bazowy miał dodatkowy commit `5a5ddae`, którego nie przeniesiono automatycznie do nowej gałęzi. Istniejącego zmodyfikowanego raportu `jarvis-core/information-pipeline-results.json` nie należy dołączać do PR. Inne repozytoria i lokalne zmiany Windows/SHARED nie są częścią tej zmiany.

Przejrzano otwarty PR #1 `prime/core-improvements` (`4495123`): poprawki dat, planowania, streamingu llama.cpp i testów live. Nie scalono ani nie cherry-pickowano PR. Jego wyniki nie są dowodem testów tej gałęzi. Niektóre istniejące walidatory kontraktów mają niezależne problemy opisane w PR #1; ewentualny wynik negatywny należy zachować w raporcie.

Zweryfikowano rzeczywiste implementacje `AuthController`, `JarvisAuthService`, `JarvisAuthInterceptor`, `JarvisWebSocketAuthInterceptor`, `CurrentUserContext`, `SQLiteJarvisAuthRepository`, `IntegrationAuthorizationPolicy`, `DefaultToolManager`, oba transporty WebSocket, SSE handoff oraz ścieżki rozmów, planów, outputów, workspace i Google OAuth. Kontrola uprawnień jest rozszerzeniem istniejących kont i tabel sesji. Granica ruchu HTTP znajduje się we wspólnych filtrach; nie opiera się wyłącznie na listach endpointów po stronie klienta.

## Naprawione problemy

| ID | Problem i skutek | Poprawka i dowód |
|---|---|---|
| RA-01 | Dowolny Origin WebSocket, brak wspólnej granicy proxy | Filter sprawdza Origin wszystkich żądań i oba WS; forwarding tylko z dokładnych IP proxy, HTTPS i zgodny publiczny authority. Testy RemoteBoundaryFilter i socket smoke. |
| RA-02 | Długoterminowy Bearer w query WS trafiał do URL/logów | Usunięto `access_token`. Pozostaje nagłówek Bearer oraz jednorazowy ticket 30 s, związany z endpointem i sesją. Testy replay/path binding. |
| RA-03 | Otwarty WS zachowywał dostęp po wylogowaniu/blokadzie | Weryfikacja sesji przed każdą wiadomością i co 1 s; zamknięcie 1008. Hash sesji, nie token, w atrybutach WS. Test aktywnego połączenia. |
| RA-04 | Aktuator nie był objęty interceptorem `/api/**` | Interceptor również dla `/actuator` i `/actuator/**`, wymaga `system.admin`; wzory proxy ukrywają go z internetu. |
| RA-05 | Samo uwierzytelnienie nie ograniczało powierzchni administracyjnej | Polityka REST mapuje znane ścieżki na uprawnienia, nieznane API wymaga `system.admin`. Zarządzanie kontami dodatkowo wymaga aktualnego ADMIN. |
| RA-06 | Agent mógł dojść do narzędzi poza uprawnieniami konta | Bramka w rzeczywistym DefaultToolManager przed wykonaniem, również dla dynamicznych tools. Exact grant operacji, domyślna odmowa nieznanych tools; istniejące AgentScope/ExecutionCapabilities i zgody Google nadal obowiązują. |
| RA-07 | Globalny log i nieoznaczone zdarzenia były rozsyłane do użytkowników WS | Tylko ADMIN odbiera globalne logi/zdarzenia bez właściciela; pozostałe zdarzenia filtruje ownerUserId. Diagnostyka testera zwraca własne taski. |
| RA-08 | SSE handoff dało się zużyć w cudzym kontekście po przejęciu identyfikatora | Consume wymaga zgodności właściciela; obce żądanie nie usuwa handoffu. Limit jednocześnie oczekujących żądań. Regresja Alice/Bob. |
| RA-09 | Cache doboru workflow używał samego conversationId; wspólny vault mógł wejść do promptu użytkownika | Cache jest również nazwany właścicielem; automatyczny preload wspólnej wiedzy wymaga `knowledge.shared`. Rola nie nadaje tego użytkownikowi/testerowi automatycznie. |
| RA-10 | Brak administracyjnego blokowania i pełnej revokacji | Aktualizacja konta/grantów, blokada, reset hasła i revoke-all w istniejącym auth; sesje odczytują aktualną rolę/active. Granty SQLite przeżywają restart. |
| RA-11 | Publiczne przejęcie pierwszego administratora przez ingress | Bootstrap odrzucany przez proxy i spoza LAN; dodatkowo weryfikowany lokalny Host/origin przeciw DNS rebinding. W produkcji wymagana kontrola pierwszego startu. |
| RA-12 | Brute force i nadmierna alokacja wejścia | Login admission 10 prób/peer/min i globalna osłona, ograniczona mapa; limity rozmiaru request/frame/upload, otwartych WS i pending/tickets. Nie są to limity AI dzienne ani na czas aktywnej pracy. |
| RA-13 | Hasła/tokeny mogły trafić do automatycznego toString rekordów | Redakcja AuthRequest/AuthResponse/AuthenticatedSession. Nowe security events zawierają identyfikator aktora/celu i wynik, bez poświadczeń. |
| RA-14 | Niespójny status błędnego loginu 400 przez globalne advice | Login emituje 401 bez zagnieżdżonej przyczyny zmieniającej status; smoke wymaga 401. |
| RA-15 | ThreadLocal mógł pozostać w wątku servlet po rozpoczęciu async | Clear na wejściu, po zakończeniu i `afterConcurrentHandlingStarted`. Asynchroniczny stream zachowuje jawny owner. |
| RA-16 | Konto AI mogłoby działać w instancji produkcyjnej lub zachować wcześniejszą sesję po wyłączeniu test-instance | Tworzenie/promocja/logowanie AI_TESTER wymaga test-instance; istniejące sesje testera są również odrzucane poza nim. Brak uprawnień Google/system/account administration również przy błędnych dodatkowych grantach. |

## Ochrona istniejąca i granice dowodów

Istniejące hasła używają solonego PBKDF2-SHA256, a sesje losowych 256-bit tokenów i SHA-256 w bazie. Nie zastąpiono ich drugim systemem JWT. Bearer nie jest cookie: CSRF nie uzyskuje automatycznie sesji; Origin dodatkowo ogranicza przeglądarki. UI używa textContent, CSP i tokenu w pamięci, bez renderowania HTML modelu. Żaden frontend nie nadaje sam uprawnień.

Rozmowy i historia SQLite filtrują `user_id`; taski i dokumenty Companion mają owner namespace; output store filtruje owner; GoogleOAuth i ConnectedAccountRepository przyjmują właściciela i provider, a tokeny są szyfrowane istniejącą implementacją. Windows bridge wybiera urządzenie po właścicielu sesji. Sprawdzono te mechanizmy i istniejące testy, ale nie deklarujemy kompletnego dowodu izolacji każdego istniejącego pluginu.

HttpWebPageReader ma walidację URI, kontrolę adresów DNS i blokowanie niepublicznych destination w resolverze połączenia. Narzędzia hosta/dynamiczne nie stają się bezpieczne tylko dlatego, że mają nazwę READ — dlatego wymagają exact grant lub administratora. Istniejące testy traversal/archiwów/workspaces i SSRF pozostają w pełnym zestawie; nie testowano zewnętrznej sieci docelowej.

## Pozostałe ryzyka i prace przed publikacją

1. **Środowisko, TLS i ingress niezweryfikowane live.** Ubuntu, systemd, domena, Access, firewall, izolacja portów i realne HTTPS/WSS wymagają testów operatora. Konfiguracje są wzorami, nie uruchomionym wdrożeniem.
2. **Zależności.** Nie wykonano kompletnego aktualnego SCA/CVE scan ani niezależnego pentestu. Stos zależności bazowej gałęzi wymaga kwalifikacji przed internetem; sam zielony Maven tego nie zapewnia.
3. **Izolacja systemowa PRIME.** Dostarczono profil i procedurę osobnej instancji; nie utworzono VM/kontenera ani konta na serwerze. Test-instance nie izoluje systemu plików/sieci/GPU. Nie wolno skierować Test Core do produkcyjnych runnerów lub mountów.
4. **Inference.** Nie dodano brokera współdzielonego GPU ani per-user wyboru modelu. PRIME nie może sam zmieniać globalnego modelu; administrator Test Core wybiera testowany runner. CPU/dedykowany host zapewnia bezpieczniejszą pierwszą izolację niż dwa rywalizujące GPU procesy.
5. **Pełne Web UI.** MVP nie zawiera pełnego panelu zarządzania kontami, edytora planów, per-user inference ani automatycznego replay SSE. Konta, uprawnienia, historia i zadania mają API. Render i testy przeglądarkowe/mobile pozostają do kwalifikacji; test serwowania plików nie jest testem interakcji UI.
6. **Google live.** Nowa ścieżka callbacku ma testy z mockiem, ale realna konfiguracja klienta Web/Desktop i cały consent wymagają kwalifikacji. Nie udostępniać produkcyjnego Google testerowi.
7. **Logi i sekrety starszych komponentów.** Ograniczono wyciek między użytkownikami i nowe rekordy auth, ale nie zweryfikowano każdej ścieżki logowania pluginów/SDK. Konieczna kontrola logów przy prawdziwych błędach dostawców. Logi administratora mogą zawierać prywatne wyniki narzędzi; nie publikować ich.
8. **Długie zadania i restart.** Admission, heartbeat i cursor nie gwarantują exactly-once ani odzyskania procesu z utraconą generacją. Wymagane próby restartu/awarii i reconciliation efektów. Nie wykonano 24/7 soak ani rzeczywistych prób Ollama/llama.cpp/GGUF Vision.
9. **Wspólna wiedza i legacy.** Globalny vault jest współdzielonym zasobem, domyślnie niedostępnym USER/AI_TESTER; nie przerobiono całej warstwy knowledge na prywatne vaulty per użytkownik. Starszy CurrentUserContext zachowuje `local-user` dla lokalnych zadań — nowe ingress wymaga auth, lecz wewnętrzne rozszerzenia muszą propagować właściciela jawnie.
10. **Topologia proxy.** Dokładne IP zaufanych proxy nie chronią przed złośliwym lokalnym procesem. Lista zaufania musi odpowiadać rzeczywistemu deploymentowi. Nie używaj osobnego niezabezpieczonego portu management i nie pozwalaj kontenerowi samodzielnie ufać forwarding.
11. **Migracja uprawnień.** ADMIN zachowuje funkcje; USER potrzebuje jawnych grantów do narzędzi hosta/MCP i współdzielonego vault. To celowa zmiana bezpieczeństwa, którą trzeba uwzględnić w aktualnym Windows UI i istniejących kontach. Nie przyznawaj `system.admin` dla obejścia migracji.

Zmiana jest odpowiednia jako **draft PR do dalszej kwalifikacji**, nie jako potwierdzenie zakończenia całego projektu Remote Access & Security.

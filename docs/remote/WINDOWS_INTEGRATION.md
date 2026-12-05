# Kontrakt Windows: HTTPS/WSS i bezpieczeństwo

Przejrzano lokalny `Wersebu/J.A.R.V.I.S-Windows`, branch `feature/companion-windows`, szczególnie `OkHttpBackendClient` i `WebSocketCompanionTransport`. Nie zmieniono Windows ani jego lokalnych modyfikacji. Nie wykonano live kwalifikacji klienta. Poniższe wymagania są przekazaniem dla agenta Windows.

## Zgodność obecnego protokołu

Logowanie nadal: `POST /api/v1/auth/login` z `{email,password,displayName?}`; odpowiedź `{accessToken,user:{id,email,displayName,role},expiresAt}`. Błędne dane teraz konsekwentnie zwracają **401** zamiast wcześniejszego 400 powodowanego zagnieżdżonym wyjątkiem. REST i oba upgrade WebSocket przyjmują `Authorization: Bearer <token>` — obecny Windows już ustawia ten nagłówek. Tokeny długoterminowe w `?access_token=` zostały usunięte. Nie zmieniono schematów zdarzeń czatu ani Companion.

Endpointy pozostają `/ws/jarvis`, `/ws/companion`, `/api/v1/conversations`, `/api/v1/companion/*` oraz istniejące workspaces/attachments. Użytkownik i właściciel są ustalani przez sesję, nie pole `userId` klienta. Obce identyfikatory nie nadają dostępu. Diagnostyka własnych testów: `GET /api/v1/diagnostics/self`; globalne logi/Actuator/inference wymagają administracji. Odmowa autoryzacji to 403, brak ważnej sesji 401; przekroczona pojemność login/tickets/pending streams 429, zbyt duże body 413 lub błąd parsowania dla przerwanego chunked body.

## Adres i TLS

Dodaj profile adresu Core: lokalny origin HTTP do zaufanego LAN oraz origin HTTPS domeny. Buduj URI przez parser, zachowując host i jawny port: `http -> ws`, `https -> wss`; nie zamieniaj protokołu prostym globalnym replace i nie doklejaj ścieżki dwukrotnie. Domena nie może być zakodowana na stałe. Zachowaj systemowy trust store i walidację hostname, żadnego trust-all. Własne CA instaluj świadomie w systemowym store. Nie ponawiaj Bearer do innego hosta po redirect.

## Sesje, reconnect i historia

Wylogowanie: `POST /api/v1/auth/logout` z Bearer. Reset hasła, blokada lub zmiana uprawnień unieważniają wszystkie sesje konta. Core zamyka powiązane WS kodem 1008 najpóźniej przy następnej kontroli (nominalnie do 1 s); również sprawdza sesję przed każdą wiadomością. Po 401/1008 zatrzymaj reconnect do czasu nowego logowania. Przy awarii sieci stosuj backoff z jitterem, nie resetuj lokalnego kursora historii.

Czat zachowuje requestId/conversationId/seq i `CHAT_RESUME` istniejącego kontraktu. Companion zachowuje `events.resume`, `afterSequence`, `serverInstanceId`; po `system.reset_required` pobierz snapshot i historię REST. Retencja ramek jest skończona i nie zastępuje trwałej historii. Restart Core może wymagać ponownego odczytu stanu; nie obiecuj dokładnie-jednokrotnego wykonania ani odtwarzania przerwanych efektów narzędzi. Nigdy automatycznie nie powtarzaj zapisu po utracie odpowiedzi bez reconciliation.

Token przechowuj przez Windows Credential Manager/DPAPI per użytkownik i per origin Core. Usuń go przy wylogowaniu i zmianie użytkownika; nie loguj Authorization, haseł, Google code/state ani ticketów. Przejrzany kod obsługuje token w pamięci, ale pełne bezpieczeństwo trwałego magazynu wymaga osobnej kwalifikacji Windows.

## Przeglądarki i Access

Przeglądarka, która nie może dodać Authorization podczas upgrade, pobiera `POST /api/v1/auth/ws-ticket?path=/ws/jarvis` (lub companion) z Bearer. Odpowiedź `{ticket,expiresAt}` ważna 30 s; ticket jest jednorazowy i przypisany do endpointu oraz sesji. Upgrade `wss://<host>/ws/jarvis?ticket=<ticket>`. Nie używaj ticketu ponownie przy reconnect. Proxy i telemetria muszą pomijać query string. Walidacja Origin odbywa się w `RemoteBoundaryFilter`; wildcard Spring WS służy wyłącznie przepuszczeniu do tej wspólnej kontroli, nie oznacza publicznego dostępu cross-origin.

Cloudflare Access może zwrócić stronę logowania zamiast JSON; klient musi odróżniać content-type i status. Wariant service auth wymaga `CF-Access-Client-Id` i `CF-Access-Client-Secret` na każdym REST i upgrade WSS oraz Bearer Core. Klient nie zawiera wspólnego sekretu Access w binarce. Alternatywą jest zaakceptowany deployment WARP. Samo logowanie Core nie ustanawia sesji Access.

Google OAuth Windows nadal otwiera zgodę i łapie callback na **urządzeniu użytkownika**, `http://127.0.0.1:<callback-port>/callback`, z PKCE po stronie Core. Nowy callback HTTPS jest oddzielną ścieżką przeglądarkową; nie zastępuj nim automatycznie istniejącego przepływu `pc_oauth_loopback`.

## Obowiązkowa kwalifikacja klienta

Sprawdź LAN i rzeczywisty HTTPS/WSS, poprawny i nieprawidłowy certyfikat, Access, utratę sieci w trakcie generacji, reconnect z seq, zmianę serverInstanceId, historię po restarcie, wylogowanie i blokadę konta podczas WS, równoległy LAN i WAN, Google loopback, obrazy oraz próby podmiany cudzych identyfikatorów. Ten dokument nie zastępuje testów na aktualnej binarce Windows.

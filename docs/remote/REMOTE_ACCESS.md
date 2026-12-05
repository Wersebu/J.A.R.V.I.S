# Bezpieczny dostęp zdalny Core

## Stan i bramka wydania

Zmiany są przeznaczone do przeglądu, nie stanowią zgody na publikację. `jarvis.remote.enabled=false` pozostaje ustawieniem domyślnym. Nie zmieniono DNS, firewalla, przekierowań portów ani produkcji. Testy lokalne Windows/JDK 21 nie potwierdzają środowiska Ubuntu ani GPU. Przed aktywacją zamknij wszystkie pozycje z `SECURITY_AUDIT.md` i `TEST_REPORT.md` wymagające infrastruktury.

## Weryfikacja rzeczywistego serwera

Na Ubuntu operator uruchamia `python3 deploy/remote/remote_release.py inspect`, `ss -lntp`, `systemctl cat jarvis.service` (nie publikować sekretów z jednostki), `df -h` oraz kontrolę katalogów i uprawnień `/opt/jarvis`. Potwierdź Ubuntu 22.04, JDK 21, sterownik/CUDA, RTX 4060 Ti, RAM, aktualny SHA/JAR, właściciela procesu, ścieżki baz, konfiguracji i modeli. Porównaj stan z założeniami: Core `192.168.100.10:8080`, systemd `jarvis.service`. Brak dostępu do tego hosta podczas implementacji oznacza, że te informacje nadal są założeniami.

## Konfiguracja Core

1. Zbuduj `mvn -B -ntp verify` na JDK 21. JAR: `javac-output-test/jarvis-core/jarvis-core-2.24.0-SNAPSHOT.jar`.
2. Skopiuj `deploy/remote/application-remote.properties.example` do prywatnego pliku poza Git. Ustaw własny `jarvis.remote.public-base-url`, bez ścieżki i końcowego `/`, np. origin HTTPS twojej domeny. Nie używaj `.invalid` w działającej konfiguracji.
3. Ustaw dokładne adresy IP procesów proxy w `jarvis.remote.trusted-proxies`. Domyślnie ufa się wyłącznie lokalnym proxy `127.0.0.1,::1`. Nie dodawaj całej sieci LAN ani publicznych klientów. Origin dodatkowych zaufanych aplikacji wpisuj jako pełne origins, bez wildcardów. UI najlepiej serwować z Core z tego samego origin.
4. Zachowaj `server.forward-headers-strategy=none`: Core sam sprawdza adres bezpośredniego proxy i nagłówki. Inna strategia jest odrzucana przy starcie, aby kontener nie zmienił adresu klienta przed kontrolą zaufania. Zaufany proxy musi nadpisywać `X-Forwarded-Proto`, `X-Forwarded-Host`, `X-Forwarded-For` i usuwać `Forwarded`.
5. Załaduj dodatkową konfigurację przez `--spring.config.additional-location=file:/opt/jarvis/remote.properties`. Tryb wyłączony odrzuca każde żądanie z nagłówkami forwarding oraz bezpośrednich klientów spoza sieci lokalnej. Dostęp bezpośredni LAN HTTP pozostaje dostępny; nie publikuj portu 8080.
6. Pierwsze konto twórz bezpośrednio przez LAN/loopback. Bootstrap przez proxy jest zabroniony. Użyj lokalnego adresu IP albo jawnie dopuszczonego lokalnego origin; niezaufane nazwy Host nie mogą przejąć bootstrapu przez DNS rebinding. Dalej używaj `/api/v1/auth/users` jako administrator.

## Nginx i DNS

Po audycie operator wybiera domenę i certyfikat. Renderuj `nginx.conf.template` poleceniem `envsubst '${JARVIS_DOMAIN} ${TLS_CERT} ${TLS_KEY}'`, aby zachować zmienne Nginx. Zweryfikuj wynik `nginx -t`, właściciela plików certyfikatu, odnawianie i pełny chain. Nigdy nie wyłączaj walidacji TLS w klientach.

Dla bezpośredniego reverse proxy skonfiguruj rekord A/AAAA wskazujący rzeczywisty publiczny ingress. DNS nie otwiera portów; ewentualne zmiany NAT/firewalla wymagają osobnej decyzji operatora. Udostępniaj wyłącznie HTTPS ingress, nigdy Ollamę, llama.cpp, SQLite, MCP ani porty diagnostyczne. LAN może nadal używać prywatnego adresu Core. Template blokuje publiczny bootstrap i Actuator, wyłącza buforowanie SSE i obsługuje Upgrade WebSocket. Heartbeat Core utrzymuje aktywny stream; timeout proxy jest limitem bezczynności, nie limitem czasu pracy agenta.

## Cloudflare Tunnel i Access

Użyj `cloudflared.yml.example` oraz `nginx-tunnel.conf.template` na tym samym serwerze. Cloudflared kieruje wyłącznie do `127.0.0.1:8088`, Nginx do `127.0.0.1:8080`. Ten wariant nadpisuje nagłówki na podstawie skonfigurowanego hostname i `CF-Connecting-IP`; publiczny listener Nginx nie ufa temu nagłówkowi. Nie wystawiaj portu 8088. Lokalne procesy na tym hoście są częścią granicy zaufania.

Operator tworzy nazwany Tunnel, przechowuje credentials poza repo z minimalnymi uprawnieniami i dodaje publiczny hostname/CNAME do wskazanego przez Cloudflare celu `<UUID>.cfargotunnel.com`. Nie kieruj tunelu do portów inference. Ostatnia reguła ingress zwraca 404. Najpierw utwórz politykę Access ograniczoną do własnych tożsamości i sprawdź, że nieuwierzytelniony klient jest blokowany, dopiero potem uruchom ingress. Nie uruchomiono tych operacji w ramach implementacji.

Access jest dodatkową warstwą, nie zastępuje kont Core. Przeglądarka korzysta z logowania Access i osobnego Bearer Core. Klienci natywni wymagają wsparcia Access/WARP albo nagłówków `CF-Access-Client-Id` i `CF-Access-Client-Secret` na REST i upgrade WSS. Nie używaj nagłówka Authorization dla Access, ponieważ jest zajęty przez Bearer Core. Nie osadzaj service tokenu w JavaScript. Aktualny Windows transport nie został rozszerzony o Access; do czasu wdrożenia tego kontraktu używaj zweryfikowanego WARP lub ograniczonego ingress, nie wyłączaj Access dla wygody.

Dokumentacja źródłowa: [Spring Boot forwarding](https://docs.spring.io/spring-boot/3.3/how-to/webserver.html), [Tunnel](https://developers.cloudflare.com/tunnel/get-started/), [Access service tokens](https://developers.cloudflare.com/cloudflare-one/access-controls/service-credentials/service-tokens/).

## Web UI i Google

UI jest pod `/`, używa istniejących endpointów rozmów, workspace i SSE. Token żyje tylko w pamięci karty; odświeżenie wymaga logowania. Nie używa localStorage, cookies sesyjnych ani HTML otrzymanego od modelu. Po utracie SSE nie ponawia automatycznie operacji narzędzi; historię można ponownie odczytać z Core. MVP nie zawiera pełnego edytora planów ani per-user wyboru modelu. Globalna zmiana modelu nadal wymaga administratora.

Windows zachowuje OAuth Desktop/loopback na urządzeniu użytkownika — HTTPS Core nie zmienia `127.0.0.1:<callback-port>/callback` na adres serwera. Dla przeglądarki administrator konfiguruje klienta Google typu Web z dokładnym redirect URI `<public-base-url>/api/v1/auth/google/callback`. Uwierzytelniony `POST /api/v1/auth/google/connect?service=GMAIL` (lub `CALENDAR`) zwraca URL zgody. Callback jest jednorazowy, powiązany z właścicielem i nadal ważną sesją; Core zachowuje PKCE i szyfrowane repo kont. PRIME domyślnie nie ma dostępu do Google. Jeden skonfigurowany Google client ID może wymagać wyboru między typem Web a Desktop; sprawdź obie aplikacje z konfiguracją faktycznie zarejestrowaną w Google. Nie uznano tej integracji za przetestowaną live.

## Wdrożenie, backup i rollback

`remote_release.py validate --config <plik>` sprawdza ustawienia bez zmian systemowych. `stage --config <plik> --jar <jar> --root <katalog>` kopiuje wersję do katalogu releases i zapisuje SHA-256; nie uruchamia ani nie restartuje usług. Dostęp zdalny nadal pozostaw wyłączony.

Przed użyciem aktywacji operator musi dopasować jednostkę systemd: `WorkingDirectory=/opt/jarvis`, JAR `/opt/jarvis/core.jar`, dodatkowa konfiguracja `/opt/jarvis/remote.properties`. Pliki runtime mają być poniżej tego katalogu; zewnętrzne ścieżki, symlinki, sekrety i modele wymagają osobnego backupu. Nie zmieniono istniejącej jednostki automatycznie.

Po akceptacji operator zatrzymuje usługę, wykonuje pełny backup zewnętrznych zasobów, następnie `activate --release <pełna-ścieżka-release> --confirm-offline-change`. Skrypt wymaga zatrzymanego Core, weryfikuje manifest, zachowuje bieżący JAR, konfigurację, `data`, `config`, `knowledge` i `temp-workspaces` razem z SQLite WAL. Nie uruchamia usług ani proxy. Operator uruchamia Core i wykonuje akceptację lokalną. Publikacja ingress jest osobnym krokiem po audycie.

Rollback: zamknij ingress, zatrzymaj Core, uruchom `rollback --backup <pełna-ścieżka-backupu> --confirm-offline-change`, sprawdź konfigurację i uruchom usługę. Stan sprzed rollbacku trafia do osobnego backupu; nie jest usuwany. Przywracanie danych cofa również nowe rozmowy i zmiany sesji — uzgodnij je ze stanem zachowanym. Po przywróceniu starszej bazy unieważnij sesje kont, których uprawnienia zmieniono po backupie.

Awaryjne odcięcie internetu bez zatrzymywania LAN Core: operator zatrzymuje dedykowany cloudflared albo wyłącza wyłącznie vhost/listener ingress Nginx i przeładowuje poprawną konfigurację. Nie zatrzymuj współdzielonego Nginx obsługującego inne aplikacje. Sprawdź z zewnętrznej sieci, że REST/WSS przestały działać, a LAN wciąż działa. Ustawienie `jarvis.remote.enabled=false` jest trwałą blokadą po następnym restarcie Core; samo edytowanie pliku nie przełącza działającego procesu.

# Izolowana instancja PRIME

Nie utworzono konta ani hasła na produkcji. Konto PRIME powstaje w istniejącym SQLite auth wyłącznie na Core z `jarvis.security.test-instance=true`. Endpoint tworzy od razu AI_TESTER, bez okresu działania jako USER. Administrator nie może przez API zamienić konta w AI_TESTER na instancji produkcyjnej. Tester nie otrzymuje uprawnień Google, hosta, globalnej administracji ani nadawania uprawnień. Dodatkowe granty nie obchodzą tych ograniczeń.

## Przygotowanie

Uruchom osobną VM lub kontener i osobnego użytkownika systemowego. Nie montuj produkcyjnego `/opt/jarvis`, jego baz, Gmail client JSON, klucza szyfrowania kont, vault, katalogów modeli do zapisu, socketu Dockera ani katalogu domowego administratora. Nadaj dostęp do zapisu tylko do katalogów testowych. Skopiuj JAR oraz niesekretną tożsamość `config/jarvis.md`. Użyj `deploy/remote/application-test.properties` jako dodatkowej konfiguracji z osobnego katalogu roboczego. Wszystkie względne pliki konfiguracji runnera, historii i pamięci muszą trafiać do tej instancji.

Flaga test-instance jest blokadą administracyjną, a nie sandboxem systemowym. Granicę izolacji zapewnia VM/kontener, brak produkcyjnych mountów/sekretów i kontrolowana sieć. Test Core nie powinien móc połączyć się z produkcyjnym API, bazami ani runnerami. Zmiany sieci i reguł bezpieczeństwa wykonuje operator po zatwierdzeniu projektu wdrożenia.

## Inference i praca produkcyjna

Nie współdziel zarządzanego llama-server z produkcją. Test ma własny katalog konfiguracji `config/inference-engine.json` i własne procesy. Przykład wskazuje usługę `test-ollama:11434`, która musi istnieć wyłącznie w sieci testowej. Do kwalifikacji llama.cpp użyj osobnego procesu i portu w tej sieci. Nie kopiuj pliku konfiguracji inference z produkcyjnymi kluczami API.

Na RTX 4060 Ti 16 GB dwie instancje GPU mogą wzajemnie powodować OOM i opóźnienia. Bezpieczny pierwszy wariant to produkcyjny GPU i osobny tester CPU albo osobny host/GPU dla testów. Współdzielenie GPU wymaga nadrzędnego brokera: osobne kolejki i konfiguracje, priorytet produkcji, admission według VRAM, brak przeładowania modelu używanego przez produkcję, anulowanie/reconciliation bez odtwarzania efektów narzędzi. Taki broker nie został w tej zmianie zaimplementowany; nie deklarujemy pełnej izolacji współdzielonego GPU. Nie ma dziennych limitów tokenów/wiadomości ani czasu aktywnie postępujących zadań.

## Utworzenie konta

1. Zbootstrappuj administratora testowego bezpośrednio przez lokalny adres Test Core. Użyj osobnego hasła.
2. Uruchom `python3 deploy/remote/provision_prime.py --base-url <origin-Test-Core> --admin-email <admin-test> --email <login-PRIME>`. Skrypt pyta o hasła bez echa, nie zapisuje ich ani sesji na dysku i wylogowuje administratora po operacji. Połączenia HTTPS używają standardowej walidacji certyfikatu. Dla Access można przekazać osobny service token przez chronione zmienne środowiskowe, nigdy przez repozytorium lub argumenty procesu.
3. Zaloguj PRIME przez `/api/v1/auth/login`. Nie dodawaj go jako administratora dla wygody. Potwierdź odmowę `/api/v1/auth/accounts`, `/api/v1/inference/*`, host tools i Google. Sprawdź własną diagnostykę `/api/v1/diagnostics/self` i raport JSON z UI.
4. Plany (`taskplan`), własne outputy, publiczne weather/exchange/web oraz czat są dostępne według polityki. Nieznane i dynamiczne MCP tools są domyślnie blokowane. Realne skutki uboczne testuj dopiero przez osobny bezpieczny adapter testowy; nie dodano fikcyjnej powłoki ani nie nazwano prawdziwego hosta sandboxem.

PRIME może testować aktywny model i parametry rozmowy obsługiwane przez kontrakt, ale nie może przełączać globalnego modelu. Administrator Test Core wybiera model do kolejnej serii testów przez istniejący panel inference. Nie dodano jeszcze per-user profili inference, więc pełna samodzielna kwalifikacja i konfiguracja modeli przez PRIME pozostaje zadaniem do kolejnej zmiany. Produkcja pozostaje od tego niezależna.

## Zarządzanie dostępem

`GET /api/v1/auth/accounts` pokazuje stan kont i ostatnie logowanie. Administrator używa `PUT /api/v1/auth/accounts/{id}` z `role`, `active`, `permissions` do aktualizacji; każda taka zmiana unieważnia wszystkie sesje konta. `POST .../{id}/password` resetuje hasło i sesje; `POST .../{id}/revoke-sessions` tylko unieważnia sesje. Własne uprawnienia zmienia drugi administrator, aby ograniczyć przypadkową utratę dostępu.

Grant `!chat` blokuje czat, `tool:<nazwa>:<OPERACJA>` nadaje dokładną operację, `!tool:<nazwa>:<OPERACJA>` odbiera ją. Rola USER otrzymuje kompatybilny dostęp do własnych rozmów, planów, pamięci autonomicznej, załączników i własnego Google; host/MCP/vault nie są automatycznie dozwolone. Wspólny vault wymaga osobnego `knowledge.shared` i osobnych uprawnień narzędzia. Ta zgoda oznacza świadome udostępnienie wspólnego repozytorium wiedzy, nie prywatną przestrzeń użytkownika.

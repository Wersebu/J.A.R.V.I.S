# Weryfikacja Dynamic Resource Management

Data: 2026-11-29. Java 21.0.9, Maven offline, Windows. Źródła na `feature/companion-core`; bez wdrażania na serwer i bez modyfikacji Windows UI.

## Pełna regresja Core

`dynamic-resource-final-validation.log`: **BUILD SUCCESS**, 1231 testów, 0 failures, 0 errors, 7 pominiętych (testy live/diagnostyczne wymagające osobnego środowiska). Testy lokalnego HTTP wymagały wykonania poza sandboxem; w sandboxie połączenia loopback były blokowane. Nie zmieniano zabezpieczeń aplikacji w celu uruchomienia testów.

Polecenie z workspace: `./semantic-hotfix-build.ps1 -Goal test -Log dynamic-resource-final-validation.log`. Skrypt używa istniejącej lokalnej instalacji JDK 21 i zależności Maven. Logi znajdują się w katalogu nadrzędnym `SERVER`.

## Końcowe sprawdzenie kontraktu i trwałej historii

Po pełnej regresji usunięto również licznikowe progi agentów w SemanticOrchestrator i dodatkową ścieżkę usuwania historii powyżej 1000 zadań. `dynamic-resource-contract-final.log`: **BUILD SUCCESS**, 75 testów, 0 failures/errors, 3 pominięte live. Test odtwarzania 1005 zapisanych zadań potwierdza brak usunięcia najstarszego wyniku przez samą liczebność historii.

## Końcowe sprawdzenie Memory Engine i backendów

Po rozszerzeniu adaptacyjnego wejścia na Memory Engine i orchestration: `dynamic-resource-memory-final.log`: **BUILD SUCCESS**, 133 testy, 0 failures/errors, 3 pominięte. Sprawdzono kontekst, profile inferencji, Memory Engine, routing semantyczny, kontrakt promptów i adaptery obu silników.

## Końcowe sprawdzenie postępu i zabezpieczeń

`dynamic-resource-progress-final.log`: **BUILD SUCCESS**, 211 testów, 0 failures/errors/skipped. Sprawdzono native/legacy runtime, completion gates, autoryzację, duplikaty, naprawę błędów narzędzi i planowanie. Fingerprint dowodów ignoruje m.in. requestId, timestamp, query i offset: samo odświeżanie metadanych nie odnawia budżetu pracy.

Testy progowe obejmują:

- 425 udanych odczytów, przekraczających dawny absolutny limit 400 tur, a następnie 5 kolejnych fragmentów odpowiedzi zakończonych `length` i poprawne zakończenie.
- Raport helpera przekraczający 8000 znaków zachowany w pełnym wyniku mimo skompresowanego widoku rodzica.
- Plan z 300 krokami i długim celem odtworzony z dysku.
- Ponad 128 przyjętych zadań; jawny opcjonalny limit użytkownika nadal egzekwowany.
- Bezterminowe zadania null/0, dodatni termin 7200 s, odrzucenie wartości ujemnej, istniejące anulowanie i timeout.
- Odroczenie inferencji przy niedostatecznym RAM, a następnie przyjęcie po poprawie pomiaru; zachowanie slotów i rezerwacji interaktywnej.
- Nieaktualne/brakujące pomiary nie spełniają jawnie wymaganej rezerwy; rezerwa RAM rośnie wraz z zmierzoną pamięcią fizyczną.
- Właściwy tokenizer i szablon rezydentnego llama.cpp oraz fallback przy niedostępności endpointu i multimodalności.
- Kontynuacja rozmowy przez więcej niż 3 fragmenty bez ujawniania JSON i argumentów narzędzi.
- Stare dowody nie mogą potwierdzić ponownie uruchomionego kroku planu przez zbieżność znaczników czasu.

## Końcowe sprawdzenie tokenizera

`dynamic-resource-tokenizer-final.log`: **BUILD SUCCESS**, 20 testów, 0 failures/errors. Dodatkowo potwierdzono oddzielne rezerwowanie tokenów definicji narzędzi, gdy endpoint apply-template nie uwzględnia ich w zwracanym promptcie.

## Audyt statyczny i kontrakty

`python SERVER/scripts/audit_core_limits.py`: 1924 kandydatów w 238 plikach produkcyjnych; CSV rozróżnia wnioskowaną kategorię i propozycję adaptacji. `git -C SERVER diff --check`: bez błędów. Schematy JSON 1.6.0 zachowują stare poprawne wartości, rozszerzając timeout i liczbę kroków.

## Granice sprawdzenia

Nie przeprowadzono pomiarów RAM/VRAM na docelowym GPU, live benchmarków Ollama/llama.cpp ani ręcznego testu działającej aplikacji Windows. Zgodność UI sprawdzono przez istniejące testy kontraktów Core. Nie przeładowywano rzeczywistych modeli i nie zmieniano aktywnej konfiguracji serwera. Nie należy utożsamiać zielonych testów jednostkowych/HTTP z dowodem, że dowolny model i kontekst zmieszczą się na docelowym sprzęcie.

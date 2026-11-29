# Kontrakty promptów Core — 2026-11-29

Kontrakt publiczny pozostaje 1.9.0. Zmiana dotyczy instrukcji do modelu, nie Windows ani formatu zdarzeń.

## Własność instrukcji

`config/jarvis.md` przechowuje osobowość, język, preferencje, zachowanie, bezpieczeństwo i reguły biznesowe. Nie definiuje formatu odpowiedzi modelu. Preferencje globalne i folderowe zachowują istniejące limity i priorytety. Nie mogą zmienić kontraktu dostarczonego przez Core.

| Etap | Kontrakt generowania | Właściciel |
| --- | --- | --- |
| Semantic ROUTE / SCOPED_PLAN | JSON według schematu przy structured output; w trybie natywnym tylko `orchestration__decide` | `SemanticOrchestrator`, `ResponseGenerationContract` |
| Odpowiedź zwykłej rozmowy / agregacja | schema `action: DIRECT`, `answer`; lub natywne `conversation__answer` dla wybranej ścieżki bez structured output | `VisibleModelStream`, `ResponseGenerationContract` |
| Pętla narzędzi | rzeczywiste wywołania z aktualnego katalogu; końcowa treść sprawdzana względem dowodów | `NativeToolLoopService`, walidatory celu |
| Worker / analiza bez narzędzi | wynik przypisanego zadania, bez odziedziczonych kontraktów routera | `AgentScope`, etapy workerów |
| Starsza ścieżka bez semantic orchestration | `type: FINAL_ANSWER / TOOL_REQUEST / CLARIFICATION` | `MainModelIntegratedToolTrigger` oraz parsery `ModelExecutionStage` |
| Moderacja / tytuł / ekstrakcja pamięci | osobny lokalny schemat albo tekst tytułu, bez tożsamości całego głównego agenta | odpowiednie serwisy |

`ANSWER` pozostaje obsługiwanym aliasem wejściowym w istniejącym parserze widocznych odpowiedzi; aktualne instrukcje schema żądają `DIRECT`. DIRECT routera jest klasyfikacją, nie potwierdzeniem wykonania. Żaden stary JSON z `delta.content` nie zastępuje wymaganego natywnego wywołania. Reasoning, content i tool calls nadal są oddzielone.

Prompt zwykłej rozmowy pomija znane sekcje wykonawcze, ogólny katalog z sekcji 30 i neutralny opis autorytetu kontraktu z sekcji 32. Konkretny kontrakt dodaje bezpośrednio etap generowania. Pełna tożsamość dla ścieżek narzędzi zachowuje te reguły; preferencje użytkownika, osobowość i obowiązkowe bezpieczeństwo nie są przycinane. Regresja uwzględnia 8000 znaków ustawień, rzeczywisty margines protokołu Ollamy 409 tokenów przy kontekście 8192, schemat oraz dodatkową wiadomość naprawy koperty.

Wybór ścieżki i silnika pozostaje istniejący: przypięte możliwości modelu oraz wybrana ścieżka Core. Każda próba naprawy dostaje tylko kontrakt aktualnego transportu. Router przy natywnej naprawie nie zachowuje instrukcji „return JSON”. Nie zmieniono GPU, Jinja, modelu, slotów, budżetowania ani walidacji dowodów.

## Audyt pełnego dokumentu i innych źródeł

Przejrzano cały `jarvis.md`: 1–5 osobowość/język/styl; 6–7 załączniki; 8–13 trwała wiedza i autoryzacja; 14–28 biznesowy Store Audit; 29 workflow graficzny; 30 możliwości; 31/31a zachowanie i autonomia; 32 format; 33 kontynuacja; 34–35 awarie i limity; 36–38 jakość i zasady końcowe.

Usunięto nazwy starych decyzji i przykłady kopert z sekcji 31/32, a semantykę odpowiedzi i pytań zachowano bez etykiet transportowych. Sekcja 31a nie narzuca już `plan__create`, konkretnej nazwy narzędzia PC/MCP ani gwarancji nieograniczonego utrzymywania połączenia. Sekcja 33 uznaje prawdziwe zadania w tle wyłącznie z potwierdzonym task ID. Sekcja 37 mówi o odpowiedzi użytkownikowi. Skrót Store Audit w sekcji 38 jest zgodny z kanonicznym porządkiem dataset → verify → preferences → workflow → geolocation → submit → tabela. Reguły bezpieczeństwa i biznesowe pozostały.

Sprawdzono aktywne Markdown `config`, `knowledge`, `docs/vault`: brak pozostałych globalnych instrukcji tych starych kopert w workflow. Pozostałe przykłady JSON datasetu są argumentami domenowymi, nie formatem odpowiedzi. Archiwalny draft modularizacji oznaczono jako nieaktualny w zakresie formatów; historyczne opisy incydentów w README pozostają historią, nie instrukcjami modelu. Katalog `HEAD` i kopie archiwalne nie są źródłami runtime i nie zostały zmienione.

Przejrzano miejsca generowania w Java: główny prompt, routing, visible answer/repair, native tool loop/continuation, tool final synthesis/guards, legacy trigger/repair, moderacja i tytuły. Naprawiono konflikt routera i dwuznaczną instrukcję visible repair. Lokalne kontrakty legacy oraz parsery nie zostały usunięte: nadal mają konsumentów, również do wykrywania kopert wyciekających z pętli. Starsze skrypty smoke z fikcyjnymi `FINAL_ANSWER` są symulacjami starszej ścieżki i nie kwalifikują produkcyjnego modelu.

## Stary plik na serwerze i aktualizator

Tożsamość jest zewnętrznym plikiem `jarvis.ai.identity-file`, domyślnie `file:config/jarvis.md`, względem katalogu pracy usługi. Wymiana JAR nie aktualizuje tego pliku. W repozytorium nie ma skryptu aktualizatora odpowiadającego pokazanemu wcześniej `UPDATE SUCCESSFUL`; nie można potwierdzić jego polityki kopiowania ani aktualnej zawartości serwera bez odczytu na hoście.

`FileSystemPromptService` loguje przy zmianie pliku `IDENTITY_PROMPT path sha256 originalChars effectiveChars legacyMigrated policy=stage-contract-v2`. Hash dotyczy rzeczywistych bajtów UTF-8 pliku, przed trim/migracją. Log nie zawiera instrukcji ani preferencji. `IdentityPromptPolicy` migruje znany stary tekst w pamięci, także przy budowaniu promptu z alternatywnego źródła. Nie zapisuje ani nie nadpisuje konfiguracji. Dodatki użytkownika pozostają; nierozpoznany zmodyfikowany blok starego protokołu kończy się jawnym `IDENTITY_PROTOCOL_CONFLICT`, zamiast usuwać nieznaną treść lub podawać sprzeczny prompt.

Operator powinien sprawdzić faktyczną ścieżkę/hash w runtime, porównać z plikiem repozytorium i scalić techniczne zmiany z własną kopią po wykonaniu prywatnego backupu. Nie kopiować całego domyślnego pliku nad spersonalizowaną konfiguracją. Nie zapisywać sekretów z `systemctl cat` w publicznym raporcie.

## Weryfikacja

`ProductionPromptContractTest` używa pełnego aktualnego pliku oraz pełnego poprzedniego pliku produkcyjnego. Sprawdza brak kopert legacy, osobowość i bezpieczeństwo, oba widoczne kontrakty na granicy providera, migrację bez zapisu, zachowanie nieznanych dodatków oraz odrzucenie odtworzonego `FINAL_ANSWER` na ścieżce natywnej. Odpowiedzi providera w tej regresji są kontrolowane: to nie test jakości modelu. Testy transportu i całego pipeline pozostają wymagane. Dowodem końcowym dla GPT-OSS Vision V2 będzie dopiero realne żądanie z pełnym efektywnym promptem po wdrożeniu; dotychczasowe uproszczone próby operatora nie zastępują tego sprawdzenia.

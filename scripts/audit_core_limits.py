"""Reproducible static candidate inventory; no credentials or runtime data are read."""
from pathlib import Path
import csv, re
ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "docs" / "resource-management"
PATTERN = re.compile(r"Math\.min\(|\.sub(?:string|List)\(|readNBytes\(|static final (?:int|long|double|Duration)|[\w.)]\s*(?:<=|>=|<|>)\s*-?\d|Semaphore\(|ThreadPoolExecutor\(|BlockingQueue\(|MAX_[A-Z_]+|max[A-Z]\w*|\.limit\(|\.timeout\(|Duration\.of(?:Seconds|Minutes|Millis)|TimeUnit\.\w+\.toNanos|(?:size|length)\(\)\s*[<>]=?\s*\d|(?:max-|timeout-|budget|concurrency|reserved-output)")
def classify(path, text):
    lower = (str(path)+" "+text).lower()
    if any(x in lower for x in ("authentication", "authorization", "permission", "approval", "safety", "maxattempts")):
        return "SECURITY", "Ochrona autoryzacji i bezpiecznego wykonania", "Zachować; nie ponawiać automatycznie skutków ubocznych"
    if any(x in lower for x in ("context", "token", "embedding", "image", "vram", "gpu", "ram", "batch", "heap")):
        return "PHYSICAL_OR_CONTEXT", "Budżet pojedynczego żądania, modelu, alokacji lub porcji danych", "Weryfikować względem modelu/slotu i pomiarów; kompakcja, archiwum i kolejne porcje zamiast końca zadania"
    if any(x in lower for x in ("repeats", "duplicate", "failure", "repair", "recovery", "stagnant", "noprogress")):
        return "PROGRESS_GUARD", "Wykrywanie błędów lub powtarzania bez postępu", "Zachować ograniczone próby naprawy; resetować na rzeczywistym nowym dowodzie"
    if any(x in lower for x in ("timeout", "duration.of", "deadline", "timeunit")):
        return "DEADLINE", "Termin użytkownika lub ochrona transportu przed zawieszeniem", "Termin całego zadania tylko opcjonalny; czas pojedynczego I/O konfigurowalny i rozróżniony od pracy agenta"
    if any(x in lower for x in ("cache", "retention", "history", "entries", "purge", "revision")):
        return "CACHE_OR_RETENTION", "Kontrola pamięci podręcznej, historii lub retencji", "Trwały zapis przed usunięciem z cache; retencja użytkownika, bez usuwania niedostarczonych wyników"
    if any(x in lower for x in ("step", "calls", "iteration", "document", "searches", "agent", "capacity", "concurrency", "queue")):
        return "EXECUTION_OR_PAGE", "Porcja pracy, kolejka lub historyczny limit wykonania", "Rozróżnić stronę/slot od całego zadania; kolejkować i rozszerzać pracę przy postępie"
    return "REVIEW", "Walidacja, rozmiar pojedynczej porcji lub kandydat dopasowania statycznego", "Sprawdzić semantykę; strony i limity prezentacji nie mogą obcinać trwałego wyniku"
def main():
    OUT.mkdir(parents=True,exist_ok=True)
    rows=[]
    for module in sorted(ROOT.glob("jarvis-*")):
        for path in sorted((module/"src"/"main").rglob("*")):
            if not path.is_file() or path.suffix not in (".java", ".yml", ".yaml", ".properties"):continue
            for number,line in enumerate(path.read_text(encoding="utf-8-sig").splitlines(),1):
                if PATTERN.search(line):
                    category,why,next_step=classify(path.relative_to(ROOT),line)
                    rows.append([str(path.relative_to(ROOT)),number,category,line.strip(),why,next_step,"STATIC_CANDIDATE"])
    with (OUT/"LIMIT_INVENTORY.csv").open("w",encoding="utf-8-sig",newline="") as stream:
        writer=csv.writer(stream);writer.writerow(["file","line","category","expression","rationale_inferred","adaptive_proposal","verification"]);writer.writerows(rows)
    print(f"Scanned production sources in all jarvis-* modules: {len(rows)} candidates in {len(set(r[0] for r in rows))} files")
if __name__=="__main__":main()

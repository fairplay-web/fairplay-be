"""고정한 팀별 벡터 순위로 거리·후보 수를 비교한다. 서비스 검색 정책은 수정하지 않는다."""

from copy import deepcopy
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys

FIXTURES = Path(__file__).resolve().parent
ROOT = FIXTURES.parent.parent
BASELINE = ROOT / "docs/rag-korean-quality-2026-10-25"
CITATION = ROOT / "docs/rag-citation-guidance-2026-10-25-v2"
OUTPUT = ROOT / "docs/rag-selection-comparison-2026-10-25"


def read(path):
    return json.loads(path.read_text())


def write(path, value):
    with path.open("x") as stream:
        json.dump(value, stream, ensure_ascii=False, indent=2)
        stream.write("\n")


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def input_key(body):
    return json.dumps(body, ensure_ascii=False, sort_keys=True, separators=(",", ":"))


def input_body(row):
    return {"question": row["case"]["question"],
            "sources": {"S" + str(index + 1): source for index, source in enumerate(row["sources"])}}


def evidence_hits(case, sources):
    return [any(source["deliverableId"] == evidence["documentId"]
                and evidence["quote"] in source["content"] for source in sources)
            for evidence in case["requiredEvidence"]]


def prepare():
    plan = read(FIXTURES / "selection-plan.json")
    corpus = {row["id"]: row for row in read(FIXTURES / "corpus.json")}
    chunks = {(row["documentId"], row["ordinal"]): row["chunk"] for row in read(BASELINE / "chunks.json")}
    rows = read(BASELINE / "retrieval.json")
    assert len(rows) == 30
    citation_manifest = read(CITATION / "manifest.json")
    for relative, expected in citation_manifest["files"].items():
        if relative.startswith("src/"):
            assert digest(ROOT / relative) == expected, relative
    baseline_manifest = read(BASELINE / "manifest.json")
    for relative in ["verification/rag-korean-quality/corpus.json",
                     "verification/rag-korean-quality/cases.json",
                     "verification/rag-korean-quality/KoreanRagQuality.java"]:
        assert digest(ROOT / relative) == baseline_manifest["files"][relative], relative
    OUTPUT.mkdir(parents=True, exist_ok=False)
    paths = [FIXTURES / "selection-plan.json", Path(__file__), FIXTURES / "corpus.json",
             FIXTURES / "cases.json", FIXTURES / "KoreanRagQuality.java",
             ROOT / "src/main/resources/rag/answer-instructions.txt",
             ROOT / "src/main/resources/rag/answer-schema.json",
             ROOT / "src/main/java/com/fairplay/rag/client/OpenAiRagClient.java",
             ROOT / "src/main/java/com/fairplay/rag/service/RagPrompt.java",
             ROOT / "src/main/java/com/fairplay/rag/service/RagAnswerValidator.java",
             FIXTURES / "citation-logback.xml", BASELINE / "retrieval.json",
             BASELINE / "chunks.json", CITATION / "answers.jsonl"]
    write(OUTPUT / "manifest.json", {
        "sourceCommit": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip(),
        "files": {str(path.relative_to(ROOT)): digest(path) for path in paths}})
    matrix = []
    for distance in plan["distanceLimits"]:
        for count in plan["finalCandidateCounts"]:
            selected_rows = []
            for row in rows:
                selected, seen = [], set()
                candidates = [item for item in row["vectorRanking"]
                              if distance is None or item["distance"] < distance]
                for item in candidates[:plan["vectorCandidateLimit"]]:
                    if item["content"] in seen:
                        continue
                    document = corpus[item["deliverable_id"]]
                    assert document["teamId"] == row["case"]["teamId"]
                    chunk = chunks[(document["id"], item["ordinal"])]
                    assert chunk["content"] == item["content"]
                    seen.add(item["content"])
                    selected.append({"deliverableId": document["id"], "deliverableVersion": 0,
                                     "title": document["title"], "type": "TEXT" if document["format"] == "TEXT" else "FILE",
                                     **chunk})
                    if len(selected) == count:
                        break
                selected_rows.append({"case": row["case"], "sources": selected})
            complete = [row["case"]["id"] for row in selected_rows
                        if row["case"]["requiredEvidence"] and all(evidence_hits(row["case"], row["sources"]))]
            matrix.append({"distanceLimit": distance, "finalCandidateCount": count,
                           "completeEvidenceCases": len(complete),
                           "missingEvidenceCases": [row["case"]["id"] for row in selected_rows
                                if row["case"]["requiredEvidence"] and row["case"]["id"] not in complete],
                           "totalCandidates": sum(len(row["sources"]) for row in selected_rows),
                           "totalSourceCharacters": sum(len(source["content"]) for row in selected_rows for source in row["sources"])})
            for variant in plan["variants"]:
                if variant["distanceLimit"] != distance or variant["finalCandidateCount"] != count:
                    continue
                folder = OUTPUT / variant["id"]
                folder.mkdir()
                write(folder / "all-retrieval.json", selected_rows)
    write(OUTPUT / "matrix.json", matrix)
    current = read(OUTPUT / "current/all-retrieval.json")
    assert [row["sources"] for row in current] == [row["sources"] for row in rows]
    expected = {row["id"]: row for row in map(json.loads, (CITATION / "answers.jsonl").read_text().splitlines())}
    cache = {input_key(json.loads(row["input"])) for row in expected.values() if row["generationCalled"]}
    estimates = {}
    for name in plan["generationOrder"]:
        missing = 0
        for row in read(OUTPUT / name / "all-retrieval.json"):
            if not row["sources"]:
                continue
            key = input_key(input_body(row))
            if key not in cache:
                cache.add(key)
                missing += 1
        estimates[name] = missing
    write(OUTPUT / "planned-new-calls.json", estimates)
    print("Frozen matrix:", len(matrix), "configurations; new generation calls:", estimates)


def check_frozen():
    for relative, expected in read(OUTPUT / "manifest.json")["files"].items():
        if digest(ROOT / relative) != expected:
            raise SystemExit("고정 입력이 변경됐습니다: " + relative)


def generate(jdk_home, classpath_file):
    check_frozen()
    if (ROOT / "src/main/resources/rag/answer-instructions.txt").read_bytes() != (ROOT / "build/resources/main/rag/answer-instructions.txt").read_bytes():
        raise SystemExit("현재 프롬프트 리소스를 먼저 빌드해야 합니다.")
    write(OUTPUT / "generation-started.json", {"attemptsPerUniqueInput": 1})
    environment = dict(os.environ)
    if not environment.get("OPENAI_API_KEY"):
        for line in (ROOT / ".env").read_text().splitlines():
            if line.lstrip().startswith("#") or "=" not in line:
                continue
            key, value = line.split("=", 1)
            if key.strip() == "OPENAI_API_KEY":
                environment["OPENAI_API_KEY"] = value.strip().strip('"').strip("'")
    if not environment.get("OPENAI_API_KEY"):
        raise SystemExit("OPENAI_API_KEY가 필요합니다. 값은 출력하지 않습니다.")
    classpath = os.pathsep.join([str(ROOT / "build/classes/java/main"),
                                str(ROOT / "build/resources/main"), Path(classpath_file).read_text().strip()])
    classes = ROOT / "build/korean-quality"
    classes.mkdir(parents=True, exist_ok=True)
    subprocess.run([str(Path(jdk_home) / "bin/javac"), "-cp", classpath, "-d", str(classes),
                    str(FIXTURES / "KoreanRagQuality.java")], cwd=ROOT, check=True)
    cache = {}
    for row in map(json.loads, (CITATION / "answers.jsonl").read_text().splitlines()):
        if row["generationCalled"]:
            cache[input_key(json.loads(row["input"]))] = ("citation-final", row)
    plan = read(FIXTURES / "selection-plan.json")
    for name in ["current"] + plan["generationOrder"]:
        folder = OUTPUT / name
        rows = read(folder / "all-retrieval.json")
        missing = [row for row in rows if row["sources"] and input_key(input_body(row)) not in cache]
        if missing:
            fresh = folder / "new-inputs"
            fresh.mkdir()
            write(fresh / "retrieval.json", missing)
            with (fresh / "generate.log").open("x") as stream:
                subprocess.run([str(Path(jdk_home) / "bin/java"), "-Xmx256m",
                                "-Dlogback.configurationFile=" + str(FIXTURES / "citation-logback.xml"),
                                "-cp", str(classes) + os.pathsep + classpath,
                                "com.fairplay.rag.service.KoreanRagQuality", str(FIXTURES), str(fresh), "generate"],
                               cwd=ROOT, env=environment, stdout=stream, stderr=subprocess.STDOUT, check=True)
            new_answers = {row["id"]: row for row in map(json.loads, (fresh / "answers.jsonl").read_text().splitlines())}
            assert len(new_answers) == len(missing)
            for row in missing:
                answer = new_answers[row["case"]["id"]]
                assert input_key(json.loads(answer["input"])) == input_key(input_body(row)), "모델 입력 상한으로 후보가 달라졌습니다."
                cache[input_key(input_body(row))] = (name, answer)
        merged = []
        for row in rows:
            if row["sources"]:
                origin, answer = cache[input_key(input_body(row))]
                entry = deepcopy(answer)
                entry["responseOrigin"] = origin
                entry["newCallInVariant"] = origin == name
            else:
                entry = {"id": row["case"]["id"], "generationCalled": False,
                         "contractValid": True, "newCallInVariant": False, "responseOrigin": "no-candidates",
                         "response": {"teamId": row["case"]["teamId"], "answerable": False,
                                      "reason": "NO_RELEVANT_SOURCES", "answer": "등록된 자료에서 확인할 수 없습니다",
                                      "references": [], "limitations": []}}
            merged.append(entry)
        write(folder / "answers.json", merged)
        print("VARIANT", name, "cases", len(merged), "new calls", len(missing), flush=True)
    check_frozen()


if __name__ == "__main__":
    if sys.argv[1:] == ["prepare"]:
        prepare()
    elif len(sys.argv) == 4 and sys.argv[1] == "generate":
        generate(sys.argv[2], sys.argv[3])
    else:
        raise SystemExit("compare_selection.py prepare | generate JDK_HOME RUNTIME_CLASSPATH_FILE")

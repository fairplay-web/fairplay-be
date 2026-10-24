"""고정한 기대 근거와 실제 검색·생성 결과를 대조한다. 답변 의미는 별도로 검토한다."""

from collections import Counter
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
OUTPUT = ROOT / "docs/rag-korean-quality-2026-10-25"


def has_evidence(sources, evidence):
    return any(
        source["deliverableId"] == evidence["documentId"]
        and evidence["quote"] in source["content"]
        for source in sources
    )


def main():
    retrieval = json.loads((OUTPUT / "retrieval.json").read_text())
    answers = {
        row["id"]: row
        for row in map(json.loads, (OUTPUT / "answers.jsonl").read_text().splitlines())
    }
    corpus = json.loads((ROOT / "verification/rag-korean-quality/corpus.json").read_text())
    teams = {row["id"]: row["teamId"] for row in corpus}
    assert len(retrieval) == 30 and len(answers) == 30
    result = {"cases": [], "thresholdRetrievalOnly": []}
    for row in retrieval:
        case = row["case"]
        generated = answers[case["id"]]
        sources = row["sources"]
        delivered = list(row.get("input", {}).get("sourcesById", {}).values())
        assert all(teams[source["deliverableId"]] == case["teamId"] for source in delivered)
        evidence = case["requiredEvidence"]
        data = {
            "id": case["id"],
            "category": case["category"],
            "expectedAnswerable": case["expectedAnswerable"],
            "candidateCount": len(sources),
            "deliveredCount": len(delivered),
            "retrievedEvidence": [has_evidence(sources, item) for item in evidence],
            "deliveredEvidence": [has_evidence(delivered, item) for item in evidence],
            "contractValid": generated["contractValid"],
            "generationCalled": generated["generationCalled"],
            "actualAnswerable": generated.get("response", {}).get("answerable"),
            "sourceTeamValid": True,
        }
        result["cases"].append(data)
    for threshold in [0.7, 0.75, 0.8, 0.85]:
        complete = []
        missing = []
        counts = []
        for row in retrieval:
            selected = []
            seen = set()
            for candidate in row["vectorRanking"]:
                if candidate["distance"] >= threshold or candidate["content"] in seen:
                    continue
                seen.add(candidate["content"])
                selected.append({"deliverableId": candidate["deliverable_id"], "content": candidate["content"]})
                if len(selected) == 5:
                    break
            counts.append(len(selected))
            case = row["case"]
            if case["requiredEvidence"]:
                (complete if all(has_evidence(selected, item) for item in case["requiredEvidence"]) else missing).append(case["id"])
        result["thresholdRetrievalOnly"].append({
            "threshold": threshold,
            "completeEvidenceCases": len(complete),
            "missingEvidenceCases": missing,
            "totalCandidates": sum(counts),
        })
    valid = [row for row in result["cases"] if row["contractValid"]]
    result["counts"] = {
        "cases": len(retrieval),
        "documents": len(corpus),
        "chunks": len(json.loads((OUTPUT / "chunks.json").read_text())),
        "answerableCases": sum(row["expectedAnswerable"] for row in result["cases"]),
        "fullEvidenceRetrieved": sum(bool(row["retrievedEvidence"]) and all(row["retrievedEvidence"]) for row in result["cases"]),
        "fullEvidenceDelivered": sum(bool(row["deliveredEvidence"]) and all(row["deliveredEvidence"]) for row in result["cases"]),
        "generationCalls": sum(row["generationCalled"] for row in result["cases"]),
        "contractValid": len(valid),
        "answerableFlagMatches": sum(row["actualAnswerable"] == row["expectedAnswerable"] for row in valid),
        "inputTrimmedCases": sum(row["candidateCount"] != row["deliveredCount"] for row in result["cases"]),
        "categories": dict(Counter(row["category"] for row in result["cases"])),
    }
    path = OUTPUT / "analysis.json"
    with path.open("x") as stream:
        json.dump(result, stream, ensure_ascii=False, indent=2)
        stream.write("\n")
    print(json.dumps(result["counts"], ensure_ascii=False))


if __name__ == "__main__":
    main()

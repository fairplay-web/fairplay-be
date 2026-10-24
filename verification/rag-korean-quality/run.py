"""별도 로컬 DB에서 실제 서비스 컴포넌트로 품질 검증을 실행한다."""

import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys

FIXTURES = Path(__file__).resolve().parent
ROOT = FIXTURES.parent.parent
OUTPUT = ROOT / "docs/rag-korean-quality-2026-10-25"
DATABASE = "fairplay_rag_korean_quality_121_20261025"


def fingerprint():
    paths = [
        FIXTURES / "corpus.json",
        FIXTURES / "cases.json",
        FIXTURES / "KoreanRagQuality.java",
        ROOT / "src/main/resources/rag/answer-instructions.txt",
        ROOT / "src/main/resources/rag/answer-schema.json",
    ]
    return {
        "sourceCommit": subprocess.check_output(
            ["git", "rev-parse", "HEAD"], cwd=ROOT, text=True
        ).strip(),
        "files": {
            str(path.relative_to(ROOT)): hashlib.sha256(path.read_bytes()).hexdigest()
            for path in paths
        },
    }


def validate_fixtures():
    documents = json.loads((FIXTURES / "corpus.json").read_text())
    cases = json.loads((FIXTURES / "cases.json").read_text())
    by_id = {document["id"]: document for document in documents}
    assert len(documents) == 18 and len(by_id) == 18 and len(cases) == 30
    assert len({case["id"] for case in cases}) == 30
    for case in cases:
        assert not any("a" <= char.lower() <= "z" for char in case["question"])
        assert bool(case["requiredEvidence"]) == case["expectedAnswerable"]
        for evidence in case["requiredEvidence"]:
            source = by_id[evidence["documentId"]]
            assert source["teamId"] == case["teamId"]
            assert evidence["quote"] in source["content"]


def main():
    if len(sys.argv) != 4 or sys.argv[1] not in ("index", "search", "generate"):
        raise SystemExit("run.py index|search|generate JDK_HOME RUNTIME_CLASSPATH_FILE")
    mode, jdk_home, classpath_file = sys.argv[1:]
    validate_fixtures()
    OUTPUT.mkdir(parents=True, exist_ok=True)
    current = fingerprint()
    manifest = OUTPUT / "manifest.json"
    if manifest.exists():
        if json.loads(manifest.read_text()) != current:
            raise SystemExit("고정한 자료·질문·실행 코드가 바뀌었습니다.")
    else:
        manifest.write_text(json.dumps(current, ensure_ascii=False, indent=2) + "\n")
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
    classpath = os.pathsep.join(
        [str(ROOT / "build/classes/java/main"), str(ROOT / "build/resources/main"),
         Path(classpath_file).read_text().strip()]
    )
    classes = ROOT / "build/korean-quality"
    classes.mkdir(parents=True, exist_ok=True)
    subprocess.run(
        [str(Path(jdk_home) / "bin/javac"), "-cp", classpath,
         "-d", str(classes), str(FIXTURES / "KoreanRagQuality.java")],
        cwd=ROOT, check=True,
    )
    log = OUTPUT / (mode + ".log")
    with log.open("x") as stream:
        result = subprocess.run(
            [str(Path(jdk_home) / "bin/java"), "-Xmx256m",
             "-Dlogback.configurationFile=" + str(ROOT / "verification/spring-ai/src/main/resources/logback.xml"),
             "-cp", str(classes) + os.pathsep + classpath,
             "com.fairplay.rag.service.KoreanRagQuality", str(FIXTURES), str(OUTPUT), mode],
            cwd=ROOT, env=environment, stdout=stream, stderr=subprocess.STDOUT,
        )
    print(mode, "exit:", result.returncode, "log:", log.relative_to(ROOT))
    raise SystemExit(result.returncode)


if __name__ == "__main__":
    main()

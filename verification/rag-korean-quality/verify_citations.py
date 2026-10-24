"""기존30개 검색 결과를 그대로 보존하고 인용 지침만 바꾼 답변을 한 번씩 비교한다."""

import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys

FIXTURES = Path(__file__).resolve().parent
ROOT = FIXTURES.parent.parent
BASELINE = ROOT / "docs/rag-korean-quality-2026-10-25"


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    if len(sys.argv) != 4:
        raise SystemExit("verify_citations.py JDK_HOME RUNTIME_CLASSPATH_FILE RUN_DIRECTORY_NAME")
    jdk_home, classpath_file, run_name = sys.argv[1:]
    if not run_name.startswith("rag-citation-guidance-") or Path(run_name).name != run_name:
        raise SystemExit("전용 검증 디렉터리 이름이 필요합니다.")
    output = ROOT / "docs" / run_name
    baseline_manifest = json.loads((BASELINE / "manifest.json").read_text())
    for relative in ["verification/rag-korean-quality/corpus.json",
                     "verification/rag-korean-quality/cases.json",
                     "verification/rag-korean-quality/KoreanRagQuality.java",
                     "src/main/resources/rag/answer-schema.json"]:
        if digest(ROOT / relative) != baseline_manifest["files"][relative]:
            raise SystemExit("기준 실행의 자료·질문·도구·스키마가 변경됐습니다: " + relative)
    retrieval = BASELINE / "retrieval.json"
    if len(json.loads(retrieval.read_text())) != 30:
        raise SystemExit("기준 검색 결과30건이 필요합니다.")
    output.mkdir(parents=True, exist_ok=False)
    (output / "retrieval.json").write_bytes(retrieval.read_bytes())
    paths = [FIXTURES / "verify_citations.py", FIXTURES / "citation-logback.xml",
             ROOT / "src/main/resources/rag/answer-instructions.txt",
             ROOT / "src/main/java/com/fairplay/rag/client/OpenAiRagClient.java",
             ROOT / "src/main/java/com/fairplay/rag/service/RagPrompt.java",
             ROOT / "src/main/java/com/fairplay/rag/service/RagAnswerValidator.java"]
    manifest = {
        "sourceCommit": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip(),
        "baselineManifest": baseline_manifest,
        "baselineRetrievalSha256": digest(retrieval),
        "baselineAnswersSha256": digest(BASELINE / "answers.jsonl"),
        "files": {str(path.relative_to(ROOT)): digest(path) for path in paths},
    }
    (output / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n")
    (output / "answer-instructions.txt").write_bytes((ROOT / "src/main/resources/rag/answer-instructions.txt").read_bytes())
    (output / "verify_citations.py").write_bytes(Path(__file__).read_bytes())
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
                                str(ROOT / "build/resources/main"),
                                Path(classpath_file).read_text().strip()])
    classes = ROOT / "build/korean-quality"
    classes.mkdir(parents=True, exist_ok=True)
    subprocess.run([str(Path(jdk_home) / "bin/javac"), "-cp", classpath, "-d", str(classes),
                    str(FIXTURES / "KoreanRagQuality.java")], cwd=ROOT, check=True)
    with (output / "generate.log").open("x") as stream:
        result = subprocess.run(
            [str(Path(jdk_home) / "bin/java"), "-Xmx256m",
             "-Dlogback.configurationFile=" + str(FIXTURES / "citation-logback.xml"),
             "-cp", str(classes) + os.pathsep + classpath,
             "com.fairplay.rag.service.KoreanRagQuality", str(FIXTURES), str(output), "generate"],
            cwd=ROOT, env=environment, stdout=stream, stderr=subprocess.STDOUT)
    if digest(retrieval) != manifest["baselineRetrievalSha256"]:
        raise SystemExit("기준 검색 결과가 실행 중 변경됐습니다.")
    for relative, expected in manifest["files"].items():
        if digest(ROOT / relative) != expected:
            raise SystemExit("고정한 실행 파일이 변경됐습니다: " + relative)
    print("citation generation exit:", result.returncode)
    raise SystemExit(result.returncode)


if __name__ == "__main__":
    main()

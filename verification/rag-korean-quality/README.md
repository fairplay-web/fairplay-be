# 한국어 질문 품질 검증

행사·조사·동아리의 **합성 자료18건과 사전 고정 질문30건**으로 현재 서비스의 검색·생성 품질을 확인한다. 실제 사용자 자료나 개인정보는 사용하지 않는다. 기대 답변은 사람이 승인한 정답이 아니라 이번 검증을 위해 사전에 작성한 기준이다.

## 구성

- `corpus.json`: 세 팀의 TEXT·UTF-8 TXT·MD 원문. 파일은 BOM·CRLF를 넣어 실제 읽기 경로로 정규화한다.
- `cases.json`: 질문, 기대 answerable, 필요한 원문 구절, 확인할 수 없는 항목. 기대 결과는 모델 입력에 보내지 않는다.
- `KoreanRagQuality.java`: 실제 RagDocumentReader·RagEmbeddingText·OpenAiRagClient·RagChunkRepository·RagPrompt·RagAnswerValidator를 사용하는 실행 도구.
- `run.py`: 자료·질문·실행 코드의 지문을 고정하고 기존 결과 덮어쓰기 없이 실행한다. API 키는 환경변수 또는 Git 제외 `.env`에서 읽으며 출력하지 않는다.
- `analyze.py`: 저장된 결과에서 사전 근거의 회수·전달 여부와 고정 거리 기준 비교를 계산한다. 추가 모델 호출은 하지 않는다.
- `review.json`: 사전 기대 범위와 원문에 대조한 질문별 판정·이유. 독립적인 사람 평가자의 판정은 아니다.
- `RESULTS.md`: 근거 회수·인용 계약·답변 내용·실패 원인·한계와 호출 사용량.
- `verify_citations.py`·`CITATION_RESULTS.md`: 기준 검색 결과를 고정한 인용 지침 보완 재검증. 임베딩을 다시 호출하지 않고 같은30개 질문을 한 번씩 생성한다. 전용 로그에는 클라이언트의 토큰 사용량만 INFO로 남기고 제공자 디버그·본문 로그는 끈다.
- `selection-plan.json`·`compare_selection.py`·`SELECTION_RESULTS.md`: 거리 기준·최종 후보 수20개 조합과 선택한2×2의 실제 답변 비교. 동일 입력 응답 재사용과 신규 호출을 구분한다. 질문별 판정은 `selection-review.json`에 기록한다.

질문은 전부 영문 명칭이 없는 한국어다. 따라서 현재 하이브리드 검색에서 **벡터 경로만 기여**한다. 기본 질문, 조사·표현 변경, 띄어쓰기, 동의어, 오타, 복수 조건, 여러 자료, 부분 근거, 자료 충돌, 근거 없음, 다른 팀 자료, 현재 상태, 계획·완료, 문서 속 지시를 포함한다.

## 실행 경계

전용 로컬 DB `fairplay_rag_korean_quality_121_20261025`만 사용한다. 서비스 전체 스키마를 대신하는 최소 조회용 테이블을 만들고 합성 자료와 READY 행을 넣는다. 일반 서비스의 등록 API·비동기 워커·HTTP·세션·CSRF·실행 제한·경합·운영 배포·부하를 검증하는 도구가 아니다. 문서 읽기·임베딩 입력 구성·실제 모델 호출·검색 SQL·모델 입력·반환 인용 검증의 품질을 연결해 확인한다.

실제 모델을 호출하므로 비용이 발생한다. 질문별 생성은 최대1회이며 제공자 자동 재시도와 성공할 때까지 반복 실행은 하지 않는다. 오류와 원시 출력은 그대로 보존한다. 본 도구는 일반 `test`에 포함되지 않는다.

## 재현 절차

Java21·로컬 PostgreSQL·pgvector와 서비스 의존성이 필요하다. `./gradlew classes`로 현재 코드를 빌드한 뒤 Gradle의 `runtimeClasspath`를 파일로 준비한다. 전용 DB가 이미 있거나 해당 출력 파일이 있으면 실행을 중단하므로 기존 실행을 재현 명목으로 덮어쓰지 않는다.

```sh
createdb -h localhost fairplay_rag_korean_quality_121_20261025
psql -X -h localhost -d fairplay_rag_korean_quality_121_20261025 \
  -c 'CREATE EXTENSION vector WITH SCHEMA public'

python3 verification/rag-korean-quality/run.py index "$JAVA_HOME" /path/to/runtime-classpath.txt
python3 verification/rag-korean-quality/run.py search "$JAVA_HOME" /path/to/runtime-classpath.txt
python3 verification/rag-korean-quality/run.py generate "$JAVA_HOME" /path/to/runtime-classpath.txt
python3 verification/rag-korean-quality/analyze.py
```

원시 결과·벡터·모델 입력·로그는 Git 제외 `docs/rag-korean-quality-2026-10-25/`에 보관한다. 합성 자료·질문과 검토 결과는 공유하고 키와 로컬 환경은 커밋하지 않는다. 새 실행은 별도 DB·출력 경로를 명시적으로 분리해야 한다.

## 판정

1. 사전 원문 구절이 검색 후보에 있는지, 실제 모델 입력에도 전달됐는지 각각 확인한다.
2. 빠졌다면 거리 임계값·순위·청크 경계·입력 상한 중 관찰한 원인을 기록한다.
3. JSON·인용 검증과 최종 내용의 타당성을 구분한다. 실제 구절을 인용했어도 답변 내용이 맞는다는 보장은 없다.
4. 답변 가능 여부, 수치·조건·부정 표현·부분 근거·충돌 처리·미확인 범위를 원문과 대조한다.
5. 한 번의 소규모 합성 검증을 운영 정확도·일관성·부하 결과로 일반화하지 않는다.

평가 설계 참고: [OpenAI 공식 평가 지침](https://developers.openai.com/api/docs/guides/evaluation-best-practices). 기준 검증에서는 서비스 코드·프롬프트·모델·검색 설정을 변경하지 않았다. 후속 인용 지침 보완에서는 프롬프트의 인용 안내만 수정하고 같은 검색 결과로 생성 단계를 비교한다. 서버의 원문 검증·모델·검색 정책은 유지한다.

## 인용 지침 보완 재검증

기준 실행의 `docs/rag-korean-quality-2026-10-25/retrieval.json`을 보존한 상태에서 변경 프롬프트를 `./gradlew classes`로 빌드한다. 아래 도구는 지정한 이름의 별도 로컬 디렉터리를 새로 만들며 기존 실행이 있으면 중단한다. 기준 자료·질문·Java 도구·응답 스키마의 지문이 같아야 하고, 새 프롬프트·실행 도구·클라이언트·검증 코드의 지문을 고정한다. 실행 시 프롬프트·도구 사본도 보존한다.

```sh
python3 verification/rag-korean-quality/verify_citations.py "$JAVA_HOME" /path/to/runtime-classpath.txt \
  rag-citation-guidance-2026-10-25-v2
```

검색 결과와 이전 응답은 덮어쓰지 않는다. 기대 결과도 유지하고 실패·회귀는 후속 보고서에 별도로 기록한다. 실제 답변 생성 비용이 발생하며 질문별1회·제공자 자동 재시도0회로 실행한다.

## 거리 기준·최종 후보 수 비교

기준 실행과 최종 인용 지침 실행의 로컬 원시 결과가 필요하다. 서비스의 거리0.7·최종5개는 유지한 상태에서 저장된 팀별 벡터 순위로 비교한다. 한국어 질문에 영문 키워드가 없고 각 팀의 청크 수가20개 미만인 범위의 실험이다. 실제 서버 쿼리 한도를 바꾸지 않는다.

```sh
python3 verification/rag-korean-quality/compare_selection.py prepare
python3 verification/rag-korean-quality/compare_selection.py generate "$JAVA_HOME" /path/to/runtime-classpath.txt
```

prepare는 고정 계획·자료·코드·이전 응답의 지문을 남기고20개 조합의 후보·근거 회수량을 계산한다. generate는 지정한2×2 조합에서 입력 JSON 내용이 달라진 경우만 호출한다. 필드 나열 순서는 비교에서 무시하지만 출처 순서는 유지한다. 같은 입력은 이전 실제 응답을 재사용하며 신규 호출로 세지 않는다. 입력 상한으로 후보가 바뀌면 조용히 통과시키지 않고 중단한다.

출력은 Git 제외 `docs/rag-selection-comparison-2026-10-25/`에 보존한다. 기존 폴더나 실행 시작 기록이 있으면 재실행을 거절한다. 실제 모델을 사용하므로 비용이 발생하며 후보별 실패도 보존한다. 이 비교를 운영 설정 변경이나 일반 JUnit 테스트로 설명하지 않는다.

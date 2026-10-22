# Spring AI 연결 검증

Fairplay의 API·인덱싱 구현에 앞서 Java 21 / Boot 4.1.2 / Jackson 3.1.7과 Spring AI 2.0.1의 연결을 확인하는 별도 도구입니다. 운영 API, 인증 구현, 인덱싱 워커, Flyway 마이그레이션을 추가하지 않습니다. Spring AI 의존성은 `ragVerification` 실행 경로에만 포함되며 서버 실행 파일에는 포함되지 않습니다.

API와 도메인 계약의 기준은 [RAG 도메인 계약](https://app.notion.com/p/40121f76795a81eba173cd887ffec654)입니다. 계약 확정과 연결 검증 통과를 서비스 구현·운영 배포 완료로 해석하지 않습니다.

## 실행 준비

- JDK 21과 로컬 PostgreSQL, 해당 데이터베이스의 pgvector 확장이 필요합니다.
- 기본 데이터베이스는 `jdbc:postgresql://localhost:5432/fairplay_rag_practice`입니다.
- 다른 실습 DB는 `RAG_VERIFY_DB_URL`, `RAG_VERIFY_DB_USERNAME`, `RAG_VERIFY_DB_PASSWORD`로 지정합니다. 사용자 기본값은 현재 OS 사용자, 암호 기본값은 빈 문자열입니다.
- 실수로 운영 DB를 지정하지 않도록 `localhost` 또는 `127.0.0.1`의 `fairplay_rag_` 접두사 데이터베이스만 허용합니다. 애플리케이션의 `DB_URL`은 사용하지 않습니다.
- 매 실행마다 임의 이름의 전용 schema와 합성 자료를 만들고 성공·실패 후 삭제합니다. 기존 실습 테이블은 수정하지 않습니다. 강제 종료로 남은 `rag_verify_` schema는 확인 후 정리할 수 있습니다.
- 확장은 도구가 설치하지 않습니다. 별도 실습 DB를 새로 만든 경우에만 아래처럼 준비합니다.

```sh
createdb -h localhost fairplay_rag_practice
psql -X -h localhost -d fairplay_rag_practice -c 'CREATE EXTENSION vector;'
```

## 비용 없는 연결 검증

```sh
./gradlew verifySpringAi
```

실제 Spring AI 모델·ChatClient·PgVectorStore와 로컬 HTTP 대체 제공자, 실제 PostgreSQL을 사용합니다. OpenAI 키를 읽거나 외부 모델을 호출하지 않습니다. 일반 `test`, `build`, `bootJar`에서도 이 도구를 자동 실행하지 않습니다.

확인하는 계약은 다음과 같습니다.

- 임베딩 모델·512차원·배열 index 대응과 순서가 다른 결과의 처리
- PgVectorStore의 팀 metadata 필터
- 현재 원문의 팀·version·READY 조건을 적용한 뒤 top-k 제한
- 수정·삭제·준비 중인 자료의 검색 제외
- Chat Completions의 모델·추론·출력 한도·store=false·엄격한 JSON 요청
- 근거가 있는 답변과 근거가 없는 답변, 미등록 출처·원문에 없는 인용·근거 유무 불일치 차단

대체 제공자 요청 내용 검사는 설정한 공개 요청 계약의 확인입니다. 애플리케이션 구현의 private 메서드·호출 순서를 검증하는 단위 테스트를 추가하지 않습니다.

## 유료 실호출 검증

```sh
./gradlew verifySpringAiLive
```

별도로 명시적으로 실행할 때만 OpenAI를 호출합니다. `OPENAI_API_KEY` 환경 변수를 우선 사용하며 없으면 Git에서 제외된 `.env`의 같은 속성을 읽습니다. 키는 출력하지 않습니다. 키에는 Embeddings 및 Chat Completions 쓰기 권한이 필요합니다. 기존 Responses API 권한만으로 Chat Completions 호출이 허용된다고 가정하지 않습니다.

합성 문서 5건을 한 번에 임베딩하고, PgVectorStore 검색용 질문 1회와 전용 조회용 질문 1회를 임베딩합니다. 생성은 예산 질문·자료에 없는 대관료 질문 각 1회입니다. 성공 시 **임베딩 3회 + 생성 2회**, 자동 기술 재시도 0회입니다. 최초 실패에서 중단하며 임의로 다른 모델이나 API로 우회하지 않습니다. 실제 팀 자료는 전송하지 않습니다.

모델은 `gpt-6-luna`, 추론은 `none`, 출력 상한은 1,024토큰입니다. 임베딩은 `text-embedding-3-small` 512차원입니다. 새로운 사용자 요청 없이 반복 실호출하지 않습니다.

결과는 `build/reports/rag-verification/local.json` 또는 `live.json`에 기록합니다. 단계와 요청 시도 수·성공 응답의 토큰을 기록하고 질문·원문·키는 기록하지 않습니다. `explicitCallInputTokens`에는 전용 임베딩 호출과 완료된 생성만 포함되며 PgVectorStore 내부 질문 임베딩은 빠져 있으므로 전체 비용으로 환산하지 않습니다. 보고서의 토큰 수는 실패한 요청의 과금 유무를 증명하지 않습니다.

## 적용 판단과 검증 경계

Spring AI의 `EmbeddingModel`과 `ChatClient`는 RAG에 사용할 수 있습니다. Spring AI 2.0의 OpenAI ChatClient 경로는 Chat Completions이므로, 기존 AI 검토의 직접 Responses API 구현을 바꾸지 않습니다.

PgVectorStore의 metadata 필터는 같은 팀만 제한하지만 원본 산출물 테이블의 현재 version·준비 상태와 JOIN하지 않습니다. 검증 자료에 남겨 둔 오래된 청크와 PREPARING 청크가 단순 metadata 조회에 포함되는 것을 확인하고, 원본과 JOIN하는 전용 조회에서는 제외되는지 비교합니다. 서비스 구현은 비즈니스 상태를 JPA로 다루고 원본 JOIN·벡터 정렬을 수행하는 전용 조회를 사용합니다. 유료 임베딩 호출은 DB 트랜잭션 밖에서 수행하고, 저장·READY 전환은 후속 구현에서 원자적으로 처리해야 합니다.

이 도구는 인증 세션·CSRF·가입/탈퇴 경합·현재 서비스의 실제 산출물 생명주기·워커 재시작·부하·일반 질문 품질을 검증하지 않습니다. 합성 자료에 대한 기술 연결 결과이며 서비스 API 계약 테스트는 API 구현 때 작성합니다. Spring AI/OpenAI SDK의 내부 직렬화에는 Jackson 2 의존성이 포함되지만, 애플리케이션의 JsonMapper 계약은 Jackson 3을 유지합니다.

Spring AI의 빈 choices 응답 경고에는 원래 prompt가 포함됩니다. 도구의 전용 로그 설정에서 Spring AI·SDK 로그를 ERROR로 제한합니다. 실제 서비스 연동에서도 본문을 포함할 수 있는 라이브러리 로그를 제한하고 계약에 필요한 처리 시간·개수·사용량만 별도로 기록해야 합니다.

공식 문서: [Spring AI 시작하기](https://docs.spring.io/spring-ai/reference/getting-started.html), [OpenAI Chat](https://docs.spring.io/spring-ai/reference/api/chat/openai-chat.html), [pgvector](https://docs.spring.io/spring-ai/reference/api/vectordbs/pgvector.html).

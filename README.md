# Fairplay Backend

Fairplay의 인증·권한과 스페이스·팀·작업·평가·리포트, AI 피드백·자료 검색 API를 제공하는 Spring Boot 백엔드입니다.

프로젝트 소개, 주요 화면, 사용 흐름과 전체 시스템 구성은 [Fairplay 조직 README](https://github.com/fairplay-web)에서 관리합니다.

[프론트엔드 저장소](https://github.com/fairplay-web/fairplay-fe) · [API 계약](docs/api.md) · [도메인 규칙](docs/domain.md)

## 로컬 실행

1. Java 21을 준비하고 PostgreSQL에 애플리케이션 전용 DB와 사용자를 만듭니다. PostgreSQL에 pgvector를 설치한 뒤 DB 관리자 권한으로 대상 DB에서 `CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA public;`을 실행합니다.
2. [`.env.example`](.env.example)을 `.env`로 복사하고 DB 접속 정보와 Google OAuth 설정을 채웁니다. 로컬 HTTP에서는 `SESSION_COOKIE_SECURE=false`를 사용합니다.
3. `./gradlew bootRun`을 실행합니다. 기본 주소는 `http://localhost:8080`입니다.

AI 검토와 RAG 모델 호출은 기본적으로 비활성화되어 있습니다. [환경 변수와 마이그레이션](docs/operations.md) · [Google Console 설정](docs/auth.md#google-console-설정)

## 테스트와 검증

- 단위 테스트는 모델 응답 구조와 인용 검증 등 개별 규칙을 확인합니다. 통합 테스트는 PostgreSQL과 Flyway를 사용해 권한, 상태 전이, 동시 요청과 리포트 공개를 확인합니다.
- [전체 사용자 흐름 테스트](src/test/java/com/fairplay/journey/UserJourneyIntegrationTest.java)는 실제 HTTP 서버에서 세션과 CSRF를 사용해 팀 참여부터 작업 완료, 동료 평가, 리포트 공개까지 검증합니다. Google 인증과 AI 모델 호출에는 모의 클라이언트를 사용합니다.
- 일반 테스트는 외부 모델을 호출하지 않습니다. 실제 모델의 답변 품질과 운영 동작은 별도로 확인해야 합니다. [테스트 DB 설정과 실행 방법](docs/testing.md)

전용 테스트 DB를 준비한 뒤 다음 명령으로 검증합니다.

```bash
./gradlew test
./gradlew --no-daemon --console=plain build
```

## 기술 스택

| 영역 | 사용 기술 |
| --- | --- |
| 애플리케이션 | Java 21, Spring Boot 4.1, Spring MVC, Gradle |
| 인증과 저장 | Spring Security, Google Identity Services, Spring Session JDBC, Spring Data JPA, PostgreSQL, Flyway |
| 검색과 모델 연동 | pgvector, Lucene Nori, PDFBox, Apache POI, Spring AI, OpenAI API |
| 인프라 | AWS EC2, EBS |

## 시스템 아키텍처

백엔드 API와 내부 워커, 데이터·파일 저장 및 모델 호출의 전체 연결은 [조직 시스템 아키텍처](https://github.com/fairplay-web#시스템-아키텍처)에서 확인할 수 있습니다. 백엔드 구성 요소와 책임은 [백엔드 아키텍처 문서](docs/architecture.md)에 정리합니다.

## 핵심 기술 구현

- **인증과 역할별 접근** · Google 팝업에서 받은 인증 코드를 서버가 교환하고 검증한 계정을 로컬 사용자와 연결합니다. Spring Session JDBC와 HttpOnly 쿠키로 로그인 상태를 유지하고, 변경 요청에는 CSRF를 검증합니다. 서비스 계층에서 스페이스·팀 소속과 담당 여부를 다시 확인합니다. [인증과 세션](docs/auth.md)
- **작업 상태와 동시 수정** · 변경 요청의 `expectedVersion`을 현재 버전과 비교하고, 권한·마감·상태 전이를 함께 검증합니다. 두 사용자가 같은 버전으로 수정하면 한 요청만 반영하고 다른 요청에는 `409 VERSION_CONFLICT`를 반환해 최신 작업을 확인할 수 있게 합니다. [작업 상태 전이](docs/domain.md#작업-완료와-재수정) · [동시 수정 테스트](src/test/java/com/fairplay/task/TaskContractIntegrationTest.java#L439)
- **AI 검토 워커** · 같은 입력의 현재 결과를 재사용하고 작업 제목·설명이나 산출물 본문이 바뀌면 기존 결과를 이전 검토로 표시합니다. 피드백은 담당자가 산출물을 보완할 때 참고하며 기여도 산정에는 완료 기록과 동료 평가를 사용합니다. [AI 검토 계약](docs/ai-review.md) · [검토 기준과 과거 확인 결과](docs/ai-review.md#수동-검토-기준과-과거-확인-결과)
- **팀 자료 검색(RAG)** · 텍스트 추출·청킹·임베딩을 거쳐 검색을 준비합니다. 질문을 받으면 벡터·키워드 후보를 재순위화하고 답변의 인용을 원문과 대조합니다. PDF는 페이지, DOCX는 추출 텍스트의 줄 단위로 인용 위치를 보존합니다. [색인·검색 흐름](docs/rag.md#검색-파이프라인)

## 기술적 문제 해결

### 벡터 검색에서 빠지는 정확한 식별자 찾기

- **문제와 선택** · 벡터 검색에서 질문의 컬럼명과 정확히 일치하는 정의가 빠진 사례가 있었습니다. 의미가 비슷한 구절은 벡터 경로로 찾고, 정확한 명칭과 식별자는 키워드 경로로 보강했습니다. 현재는 같은 본문을 묶어 한국어·영문 키워드와 벡터 후보를 모으고, 재순위화로 최대 5개 그룹을 선택합니다.
- **검증과 범위** · 동일 자료의 영문 식별자 보강 실험에서 기본 근거 질문 14개 중 필요한 구절을 찾은 수가 13개에서 14개로 늘었습니다. 이 수치는 당시 자료의 구절 회수 결과입니다. 원문 인용 검사는 모델이 제시한 구절을 확인하며, 답변 해석의 정확성은 별도 평가로 확인합니다. [과거 검색 개선 비교와 한계](docs/rag.md#과거-검색-개선-비교와-한계) · [원문 조회 계약 테스트](src/test/java/com/fairplay/rag/RagSourceIntegrationTest.java)

### 같은 평가 입력으로 일관된 리포트 만들기

- **문제와 선택** · 마감 직전의 작업 변경과 관리자의 중복 요청이 리포트 생성에 겹칠 수 있습니다. 마감과 제출 상태를 확인한 뒤 같은 팀의 생성·공개를 순서대로 처리하고, 최초 생성과 스페이스 공통 평가 비중 확정을 한 트랜잭션으로 묶습니다. 점수·작업량·배분은 계산 당시 값을 보존하고, 현재 작업 설명과 자료는 별도 조회합니다.
- **검증과 범위** · 일괄 생성 중 한 팀이 미제출이면 앞서 만든 리포트와 비중 확정이 함께 롤백됩니다. 팀별 요청과 일괄 요청을 동시에 보내도 팀당 결과·감사 기록·알림이 한 번만 확정되는지 검증합니다. 생성된 점수는 이후 자료가 달라져도 계산 당시 값을 유지합니다. [리포트 계약](docs/domain.md#리소스-응답과-리포트-생성-계약) · [스페이스 리포트 통합 테스트](src/test/java/com/fairplay/report/SpaceReportIntegrationTest.java)

### 자료가 바뀌는 동안 AI 검토 처리하기

- **문제와 선택** · 모델 응답을 기다리는 동안 담당자가 자료를 수정하거나 실행 시간이 초과될 수 있습니다. 요청은 DB에 먼저 저장하고 워커는 작업 행 잠금 밖에서 모델을 호출합니다. 응답을 저장할 때 실행 식별자와 상태를 확인해 시간 초과나 교체된 실행의 응답을 걸러냅니다.
- **검증과 범위** · 통합 테스트에서 요청 재사용과 입력 변경을 확인합니다. 단일 인스턴스에서 서버를 재시작하면 처리 중이던 요청은 중단 실패로 처리하고 아직 시작하지 않은 요청은 전체 제한 시간 안에서 이어서 처리합니다. [AI 검토 통합 테스트](src/test/java/com/fairplay/ai/AiReviewIntegrationTest.java) · [재시작 테스트](src/test/java/com/fairplay/ai/AiReviewRestartTest.java)

## 관련 기술 문서

| 문서 | 내용 |
| --- | --- |
| [시스템 아키텍처](docs/architecture.md) · [실행과 운영](docs/operations.md) | 구성 요소, 환경 변수, 스키마와 파일 저장 |
| [인증과 세션](docs/auth.md) · [API 연동](docs/api.md) | 로그인, 접근 제어, API 응답 및 오류 |
| [도메인 규칙](docs/domain.md) | 스페이스·팀 구성, 작업 상태, 평가 일정과 리포트 |
| [AI 검토](docs/ai-review.md) · [RAG 팀 자료 검색](docs/rag.md) | 모델 요청·응답, 색인, 인용 검증 |
| [테스트와 검증](docs/testing.md) | 로컬 테스트 DB와 사용자 흐름 검증 |

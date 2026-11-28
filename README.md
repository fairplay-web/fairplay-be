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

[테스트 DB 설정](docs/testing.md#테스트)에 따라 pgvector가 설치된 전용 DB를 준비하고, 아래 예시의 접속 정보를 자신의 테스트 DB 값으로 설정합니다. 테스트는 데이터를 삭제하므로 개발·운영 DB를 지정하지 않습니다.

```bash
export FAIRPLAY_TEST_DB_URL=jdbc:postgresql://localhost:5432/fairplay_test
export FAIRPLAY_TEST_DB_USERNAME=fairplay_test
export FAIRPLAY_TEST_DB_PASSWORD='test-password'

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

## 핵심 구현과 기술적 선택

| 주제 | 처리 방식과 확인할 내용 | 상세 문서·검증 |
| --- | --- | --- |
| 인증과 권한 | Google 인증 코드를 검증한 뒤 JDBC 세션으로 로그인 상태를 유지합니다. 변경 요청의 CSRF와 스페이스·팀별 업무 권한을 검사합니다. | [인증과 세션](docs/auth.md) |
| 작업 동시 수정 | 요청의 `expectedVersion`을 검사해 같은 버전의 동시 수정은 하나만 반영하고, 다른 요청에는 `409 VERSION_CONFLICT`를 반환합니다. | [작업 상태 전이](docs/domain.md#작업-완료와-재수정) · [동시 수정 테스트](src/test/java/com/fairplay/task/TaskContractIntegrationTest.java#L529) |
| 리포트 일관성 | 전체 팀 생성 중 한 팀이라도 실패하면 생성 결과와 공통 비율 확정을 함께 롤백합니다. 일괄 생성·공개를 동시에 요청해도 팀마다 결과·감사·알림은 한 번만 확정하며, 계산 당시 점수와 작업량을 보존합니다. | [리포트 계약](docs/domain.md#리소스-응답과-리포트-생성-계약) · [리포트 통합 테스트](src/test/java/com/fairplay/report/SpaceReportIntegrationTest.java#L252) |
| AI 실행과 입력 변경 | 요청을 DB에 접수하고 작업 행 잠금 밖에서 모델을 호출합니다. 결과 저장 시 실행 식별자와 상태를 확인해 시간 초과·교체된 실행의 결과가 반영되지 않도록 합니다. | [AI 검토 계약](docs/ai-review.md) · [검토 통합 테스트](src/test/java/com/fairplay/ai/AiReviewIntegrationTest.java) · [재시작 테스트](src/test/java/com/fairplay/ai/AiReviewRestartTest.java) |
| 팀 자료 검색 | 의미가 비슷한 구절은 벡터 검색으로, 정확한 명칭·식별자는 키워드 검색으로 보강하고 후보를 재순위화합니다. 답변의 인용문을 원문과 대조하며 인용 위치를 보존합니다. | [검색 파이프라인](docs/rag.md#검색-파이프라인) · [과거 비교 결과와 한계](docs/rag.md#과거-검색-개선-비교와-한계) · [원문 조회 테스트](src/test/java/com/fairplay/rag/RagSourceIntegrationTest.java) |

## 관련 기술 문서

| 문서 | 내용 |
| --- | --- |
| [시스템 아키텍처](docs/architecture.md) · [실행과 운영](docs/operations.md) | 구성 요소, 환경 변수, 스키마와 파일 저장 |
| [인증과 세션](docs/auth.md) · [API 연동](docs/api.md) | 로그인, 접근 제어, API 응답 및 오류 |
| [도메인 규칙](docs/domain.md) | 스페이스·팀 구성, 작업 상태, 평가 일정과 리포트 |
| [AI 검토](docs/ai-review.md) · [RAG 팀 자료 검색](docs/rag.md) | 모델 요청·응답, 색인, 인용 검증 |
| [테스트와 검증](docs/testing.md) | 로컬 테스트 DB와 사용자 흐름 검증 |

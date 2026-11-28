# Fairplay Backend

Fairplay의 Spring Boot 백엔드 저장소입니다. 인증·권한, 스페이스와 팀, 작업·산출물, 동료 평가·기여도 리포트와 AI 처리를 담당합니다.

서비스 목적·주요 기능·화면·사용 흐름은 [조직 소개](https://github.com/fairplay-web)에서 확인할 수 있습니다. 이 문서는 백엔드 구조와 개발·실행·운영 방법을 안내합니다.

[서비스 소개](https://github.com/fairplay-web) · [프론트엔드](https://github.com/fairplay-web/fairplay-fe) · [API 계약](docs/api.md)

## 시스템 아키텍처

```mermaid
flowchart LR
    Web["React 웹 앱"] -->|"REST · 세션 쿠키 · CSRF"| API
    Web -->|"로그인 팝업"| GIS["Google Identity Services"]
    subgraph Backend["Spring Boot 애플리케이션"]
        API["REST API"]
        Workers["AI 검토 · 자료 색인 워커"]
    end
    API -->|"인증 코드 교환 · ID 토큰 검증"| Google["Google OAuth"]
    API -->|"업무 데이터 · 세션 · 검토 접수"| DB[("PostgreSQL · pgvector")]
    API -->|"원본 저장 · 다운로드"| Files["비공개 파일 저장소"]
    API -->|"질문 임베딩 · 재순위화 · 답변"| Model["OpenAI API"]
    Workers -->|"원본 읽기"| Files
    Workers -->|"검토 · 자료 임베딩"| Model
    Workers <-->|"대기 작업 조회 · 결과 저장"| DB
```

API는 세션과 업무 권한을 검증하고 도메인 변경을 트랜잭션으로 처리합니다. 업무 데이터·세션·AI 검토 접수·검색 색인은 PostgreSQL에, 업로드 원본은 비공개 파일 디렉터리에 저장합니다.

AI 검토는 DB 접수 후 워커가 원본 자료를 읽어 처리합니다. RAG는 색인 워커가 자료를 추출·분할·임베딩하고, 질문 요청에서 키워드·벡터 검색과 재순위화를 거쳐 답변을 생성합니다. 외부 모델 호출 중에는 업무 데이터의 행 잠금을 유지하지 않습니다. 현재 AI 검토 워커와 RAG 질문 제한은 단일 백엔드 인스턴스를 기준으로 합니다.

[구성 요소와 책임 경계](docs/architecture.md) · [AI 처리](docs/ai-review.md) · [색인·검색](docs/rag.md)

## 기술 스택

| 영역 | 사용 기술 |
| --- | --- |
| 애플리케이션 | Java 21, Spring Boot 4.1, Spring MVC, Gradle |
| 인증·데이터 | Spring Security, Google OAuth, Spring Session JDBC, Spring Data JPA, PostgreSQL, Flyway |
| 검색·AI | pgvector, Lucene Nori, Spring AI, OpenAI API |
| 문서 처리 | PDFBox, Apache POI |
| 배포·자동화 | AWS EC2, EBS, systemd, GitHub Actions |

## 코드와 문서 구조

| 위치 | 역할 |
| --- | --- |
| [`src/main/java/com/fairplay/`](src/main/java/com/fairplay/) | 인증·팀·작업·평가·리포트 등 도메인별 코드. 각 도메인의 HTTP 처리, 업무 흐름, 데이터 접근과 응답을 구분합니다. |
| [`common/`](src/main/java/com/fairplay/common/) | 공통 설정, JSON과 API 오류 처리 |
| [`src/main/resources/application.yml`](src/main/resources/application.yml) | DB·세션·파일 저장·워커·모델 연동 설정 |
| [`db/migration/`](src/main/resources/db/migration/) | Flyway 스키마와 변경 이력 |
| [`ai/`](src/main/resources/ai/), [`rag/`](src/main/resources/rag/) | 모델 지침과 응답 스키마 |
| [`src/test/java/`](src/test/java/) | 단위·HTTP·DB 통합 테스트와 전체 사용자 흐름 검증 |
| [`scripts/`](scripts/) | EC2 배포 도구와 systemd 서비스 정의 |
| [`docs/`](docs/) | API·도메인 계약과 개발·운영 안내 |

## 주요 처리 기준

| 영역 | 개발 시 확인할 기준 |
| --- | --- |
| 인증·권한 | Google 인증 코드를 서버에서 교환·검증합니다. JDBC 세션과 HttpOnly 쿠키를 사용하고 변경 요청의 CSRF와 스페이스·팀·담당 권한을 검사합니다. |
| 작업 변경 | `expectedVersion`으로 동시 수정 충돌을 확인합니다. 현재 담당자가 수행 설명과 산출물 조건을 충족해 직접 완료하고, 완료 후 수정은 `DONE → REVISING → DONE`으로 처리합니다. |
| 평가와 업무 마감 | 회차를 일정에 따라 자동 개방·마감합니다. 최종 평가 시작 시각부터 작업 변경과 AI 검토 실행을 제한합니다. |
| 리포트 | 마감·제출 조건을 확인하고 스페이스 공통 비율과 전체 팀 리포트를 한 트랜잭션으로 확정합니다. 저장된 점수·작업량·배분을 조회에 사용하고, 일반 팀원에게는 공개 후 본인 점수만 제공합니다. |
| 파일·AI | 파일 원본은 인증 API로만 제공합니다. AI 검토는 선택 기능이며, 입력 변경 시 같은 트랜잭션에서 이전 결과로 표시합니다. AI 품질 점수는 기여도 계산에 사용하지 않습니다. |
| 팀 자료 검색 | 팀 권한·현재 원문 버전·색인 준비 상태로 검색 범위를 제한하고, 모델 응답의 출처와 인용을 확인합니다. |

필드·오류·상태 전이의 상세 기준은 [API 계약](docs/api.md)과 [도메인 규칙](docs/domain.md)을 따릅니다. API 일시는 한국 시간(KST) 기준이며 `2026-11-29T15:00:00`처럼 오프셋 없는 일시 문자열로 전달합니다. 날짜 전용 값은 `YYYY-MM-DD` 형식입니다.

## 로컬 실행

### 준비

- Java 21과 PostgreSQL을 준비합니다. IDE의 Gradle JVM도 Java 21로 맞춥니다.
- 애플리케이션 전용 DB·사용자를 생성하고, DB 관리자 권한으로 대상 DB의 `public` 스키마에 pgvector를 설치합니다.

```sql
CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA public;
```

### 환경 설정과 시작

```bash
cp .env.example .env
```

`.env`에 `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`와 Google OAuth 설정을 입력합니다. 로컬 HTTP에서는 `SESSION_COOKIE_SECURE=false`를 사용합니다. 앱은 실행 디렉터리의 `.env`를 읽으므로 저장소 루트에서 실행합니다.

```bash
./gradlew bootRun
```

기본 주소는 `http://localhost:8080`입니다. Flyway가 스키마를 적용하고 Hibernate가 검증합니다. AI 검토와 RAG 호출은 기본 비활성화이며, 활성화하려면 OpenAI 키와 기능별 설정이 필요합니다. 업로드 파일의 기본 저장 위치는 `./var/deliverables`이고 `DELIVERABLE_STORAGE_ROOT`로 변경할 수 있습니다.

[전체 환경 변수·DB 설정](docs/operations.md#실행-방법) · [Google Console 설정](docs/auth.md#google-console-설정)

## 테스트

Java 21과 pgvector가 설치된 별도 PostgreSQL 테스트 DB를 사용합니다. 테스트가 DB의 데이터를 삭제하므로 개발·운영 DB를 지정하지 않습니다. 접속값은 준비한 테스트 DB에 맞춰 설정합니다.

```bash
export FAIRPLAY_TEST_DB_URL=jdbc:postgresql://localhost:5432/fairplay_test
export FAIRPLAY_TEST_DB_USERNAME=fairplay_test
export FAIRPLAY_TEST_DB_PASSWORD=test-password

./gradlew test
```

CI와 같은 전체 빌드는 위 환경변수를 설정한 같은 터미널에서 `./gradlew --no-daemon --console=plain build`로 실행합니다. Google 인증 응답과 모델 응답은 테스트 대역을 사용하며, 일반 테스트는 유료 모델을 호출하지 않습니다. 실제 Google 로그인·모델 품질·운영 동작은 별도 확인 범위입니다.

[전체 사용자 흐름 테스트](src/test/java/com/fairplay/journey/UserJourneyIntegrationTest.java) · [테스트 DB 준비와 CI 안내](docs/testing.md)

## 배포와 운영

[Backend CI](.github/workflows/ci.yml)는 PR과 `main` push에서 전체 빌드·테스트를 실행합니다. `main` push에서 검증한 JAR만 후속 EC2 배포 작업으로 전달합니다. 배포 도구는 [`scripts/deploy.py`](scripts/deploy.py), 서비스 정의는 [`scripts/fairplay-be.service`](scripts/fairplay-be.service)입니다.

환경 변수·파일 저장·워커 설정과 배포 실패 시 복구 동작은 [실행과 운영](docs/operations.md)에 정리했습니다. 세션·쿠키와 프론트엔드 연동 설정은 [인증과 세션](docs/auth.md)을 따릅니다.

## 상세 문서

| 문서 | 내용 |
| --- | --- |
| [시스템 아키텍처](docs/architecture.md) | 구성 요소와 트랜잭션·처리 경계 |
| [API 계약](docs/api.md) | 요청·응답·오류와 프론트 연동 기준 |
| [도메인 규칙](docs/domain.md) | 팀 구성, 작업 완료·재수정, 평가와 리포트 |
| [인증과 세션](docs/auth.md) | Google 로그인, 세션 쿠키와 CSRF |
| [AI 검토](docs/ai-review.md) | 피드백·자료 근거·검토 시점과 실행 조건 |
| [RAG 팀 자료 검색](docs/rag.md) | 색인·검색·출처 검증 |
| [실행과 운영](docs/operations.md) | 환경 변수, 파일 저장, 마이그레이션과 배포 |
| [테스트와 검증](docs/testing.md) | 전용 DB 준비와 계약 테스트·CI |

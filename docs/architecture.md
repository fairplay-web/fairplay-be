# 백엔드 아키텍처

[README 시스템 구성도](../README.md#시스템-아키텍처)

| 구성 요소 | 역할 |
| --- | --- |
| Spring Boot API | 인증과 권한을 확인하고 작업·평가·리포트 변경을 트랜잭션으로 처리합니다. |
| PostgreSQL | 도메인 데이터와 JDBC 세션, 검토 요청과 자료 색인 상태를 저장합니다. pgvector로 검색 임베딩을 관리합니다. |
| 비공개 파일 저장소 | 산출물 원본을 보관합니다. API는 권한을 확인한 뒤 파일을 제공합니다. |
| 애플리케이션 내부 워커 | AI 검토와 자료 색인 작업을 각각 조회해 처리합니다. 외부 모델을 호출하는 동안 업무 데이터의 행 잠금을 유지하지 않습니다. |
| OpenAI API | AI 피드백, 자료·질문 임베딩, 검색 후보 재순위화와 답변 생성을 처리합니다. |

AI 검토는 요청을 DB에 접수한 뒤 워커가 실행합니다. 팀 자료 검색은 파일 등록 후 워커가 색인을 준비하고, 질문 요청에는 준비된 자료에서 근거를 찾아 답변을 반환합니다. 두 기능의 실행 조건은 각각의 문서에서 확인할 수 있습니다. [AI 검토](ai-review.md) · [RAG 흐름](rag.md#검색-파이프라인)

작업·산출물 변경으로 AI 검토 입력이 달라지면 `AiReviewService.invalidateForTaskInputChange`를 동기 호출합니다. 호출자의 기존 트랜잭션 안에서 검토를 이전 결과로 표시하며, AI 저장소의 갱신과 flush·clear 처리는 AI 도메인 내부에 둡니다. 입력 변경 판단과 권한 검사는 작업·산출물 서비스가 담당합니다.

팀 작업 목록·상세와 담당자 추천은 읽기 전용 `TaskQueryService`가 담당합니다. `TaskCommandService`는 작업 생성·수정·삭제와 개인 수행 설명 변경을 처리합니다. `TaskPolicy`는 작업 생성과 추천에 공통으로 적용하는 생성 가능 조건, 조회와 완료 요청에 공통으로 적용하는 완료 조건을 관리합니다. 완료 불가 사유는 저장된 지연 사유를 기준으로 표시하고, 완료 요청은 요청 반영 후 지연 사유를 기준으로 검증합니다.

## 기술 구성

- Java 21
- Spring Boot 4.1.2
- Jackson 3 (Spring Boot 의존성 관리)
- Gradle
- Spring Web
- Bean Validation
- Spring Security + Spring Session JDBC
- Spring Data JPA + PostgreSQL
- Flyway

환경 변수와 배포 준비는 [실행과 운영](operations.md), 세션과 역할별 접근 제어는 [인증과 세션](auth.md)에 정리합니다.

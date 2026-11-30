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

`TaskUpdatePolicy`는 작업 수정 권한·상태 전이·일정·지연 사유를 검증하고 반영할 값을 계산합니다. 담당 배분·버전·수정 가능 상태·일정의 공통 검증은 `TaskPolicy`를 사용합니다. 잠금 획득, 버전 조건부 저장, 담당 배분 교체와 감사·알림·브리핑 기록은 `TaskCommandService`의 기존 트랜잭션 안에서 처리합니다.

산출물의 생성·수정·삭제 권한은 `DeliverablePolicy`가 담당합니다. 작업에 연결한 산출물의 생성·수정에는 최소 인원 조건을 적용하고 삭제에는 적용하지 않는 기존 차이를 유지합니다. 파일 준비는 DB 잠금 전에 수행하고, 용량 검사·파일 참조 확정·AI 무효화·색인 예약은 `DeliverableCommandService`가 조율합니다.

파일 정리 큐의 저장·조회·행 잠금과 산출물·공지 첨부의 원본 참조 조회는 `FileCleanupRepository`가 담당합니다. `FileCleanupService`는 준비 파일 예약·확정, 참조된 파일 보호, 실제 파일 삭제와 재시도 흐름을 조율하며 기존 트랜잭션 전파와 정리 주기를 유지합니다.

알림 사건과 수신자 판단은 `NotificationEvents`, 전달 잠금 순서와 현재 조건 재검사는 `NotificationOutboxDeliveryService`가 담당합니다. 아웃박스 SQL과 수신자 조회는 `NotificationOutboxRepository`, 평가 마감 알림 조회는 `NotificationReminderRepository`에 둡니다. 업무 변경과 알림 접수, 알림 저장과 아웃박스 전달 완료는 각각 같은 트랜잭션을 사용합니다.

조회 응답의 필드 변환은 DTO의 `from()` 또는 생성자에서 처리합니다. 서비스는 조회·권한·트랜잭션·기준 시각과 업무 계산을 담당하고, DTO에는 준비된 데이터와 판단 결과를 전달합니다. 추가 조회와 AI 결과 JSON 파싱, 파일 읽기 및 권한·버전 재검사는 서비스에 둡니다. 알림과 RAG 색인 상태의 JDBC 저장소는 내부 조회 결과 record를 반환하고, DTO가 접근 불가 항목의 표시와 응답 필드를 구성합니다.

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

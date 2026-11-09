# 테스트와 검증

[README로 돌아가기](../README.md)

## 테스트

Java 21과 별도 로컬 PostgreSQL 테스트 DB가 필요합니다. 테스트 DB의 `public` 스키마에도 pgvector 확장을 준비합니다. [DB 설정](operations.md#실행-방법)
Google 서버 호출은 대체하며 실제 Google 계정이나 클라이언트 비밀키는 필요하지 않습니다.

```bash
FAIRPLAY_TEST_DB_URL=jdbc:postgresql://localhost:5432/fairplay_test \
FAIRPLAY_TEST_DB_USERNAME=fairplay_test \
FAIRPLAY_TEST_DB_PASSWORD=test-password \
./gradlew test
```

테스트가 사용자·세션 데이터를 삭제하므로 반드시 개발 DB와 분리된 테스트 전용 DB를 지정하세요.

테스트는 Flyway 마이그레이션, Google ID 토큰의 실제 RSA 서명 검증, 동시 가입, 세션 교체·만료·로그아웃, CSRF 및 CORS를 확인합니다.
실제 Google 팝업 로그인은 OAuth 클라이언트를 등록한 뒤 프론트엔드에서 별도로 확인합니다. [Google Console 설정](auth.md#google-console-설정)

### 전체 사용자 흐름 통합 검증

`UserJourneyIntegrationTest`는 임의 포트의 실제 HTTP 서버에서 로그인으로 발급된 세션 쿠키와 CSRF 토큰을 사용합니다. 스페이스 생성·초대·팀 신청과 승인, 작업·개인 수행 설명·TEXT/FILE 산출물, 선택 AI 검토, 직접 완료·재수정·재완료, MID/FINAL 제출과 마감, 관리자 조회·리포트 생성·공개를 순서대로 검증합니다. 별도 시나리오는 후임 리더 지정 탈퇴와 전원 동의 팀 삭제·파일 교체/정리를 확인합니다.

```bash
FAIRPLAY_TEST_DB_URL=jdbc:postgresql://localhost:5432/fairplay_test \
FAIRPLAY_TEST_DB_USERNAME=fairplay_test \
FAIRPLAY_TEST_DB_PASSWORD=test-password \
./gradlew test --tests com.fairplay.journey.UserJourneyIntegrationTest
```

사용자·팀·작업·평가는 API 요청으로 생성하며 테스트 전용 임시 디렉터리에 파일을 저장하고 종료 후 제거합니다. Google 인증 응답과 AI 모델 응답만 대체하므로 외부 API 비용이 발생하지 않습니다. 업무 시각은 테스트 시계로 이동하고 AI 처리·회차 마감·파일 정리 워커를 직접 실행합니다. 실제 Google 팝업, 실모델 피드백, 워커의 운영 주기, 프론트 화면과 배포 서버는 이 검증에 포함하지 않습니다.

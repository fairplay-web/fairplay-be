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

### GitHub Actions CI

`Backend CI`는 `main` 대상 PR의 생성·수정, `main`으로의 push, Actions 화면의 수동 실행에서 동작합니다. PR의 `Build and test` 결과에서 통과 여부를 확인합니다.

- Ubuntu 24.04 임시 실행 환경에 Java 21, PostgreSQL 16, pgvector를 준비합니다. 테스트 전용 계정·DB는 실행마다 새로 생성하며 운영 DB나 저장소 Secrets를 사용하지 않습니다.
- Gradle Wrapper로 `./gradlew --no-daemon --console=plain build`를 실행해 전체 테스트, Flyway 마이그레이션과 실행 JAR 빌드를 확인합니다. 테스트를 생략하거나 일부만 선택하지 않습니다.
- Google 인증과 AI 응답은 기존 테스트의 대체 서버·클라이언트로 확인합니다. 실제 Google 계정이나 OpenAI 키를 주입하지 않으며 유료 실호출 도구는 실행하지 않습니다.
- 같은 PR에 새 커밋을 올리면 이전 실행은 취소됩니다. 빌드·테스트 제한 시간은 20분입니다. main push는 진행 중인 배포를 취소하지 않고 동시 실행을 막습니다. 수동 CI는 별도 실행 그룹을 사용해 대기 중인 자동 배포를 취소하지 않습니다.
- 테스트 HTML 보고서와 JUnit XML은 성공·실패 시 Actions 실행 화면의 `backend-test-reports-…` 아티팩트에 7일간 보관합니다. 보고서를 내려받아 `index.html`을 열면 실패한 계약을 확인할 수 있습니다. 테스트 실행 전 단계에서 실패했다면 해당 단계 로그를 확인합니다.
- Gradle 캐시는 `main` push 실행에서만 저장하고 PR에서는 읽기만 합니다. 워크플로의 저장소 권한은 읽기로 제한합니다.

워크플로: [`.github/workflows/ci.yml`](../.github/workflows/ci.yml). PR과 수동 실행은 운영 배포를 하지 않습니다. main push 실행에서만 CI로 검증한 실행 JAR을 보관하고 후속 EC2 배포 작업으로 전달합니다. [자동 배포](operations.md#ec2-자동-배포)

CI 통과 전 병합을 반드시 막으려면 GitHub의 `main` 보호 규칙에서 `Build and test`를 필수 상태 검사로 별도 지정해야 합니다.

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

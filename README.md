# Fairplay Backend

Fairplay 서비스의 Spring Boot 백엔드 프로젝트입니다.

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

## 실행 방법

PostgreSQL에 애플리케이션 전용 DB와 사용자를 생성한 후 `.env.example`을 참고해 환경변수를 설정합니다.
로컬 JDK와 IDE의 Gradle JVM, 운영 서버의 실행 JDK는 Java 21로 맞춥니다. Gradle toolchain도 Java 21을 사용합니다.
애플리케이션은 실행 디렉터리의 `.env`를 properties 형식으로 읽습니다.
IDE의 작업 디렉터리를 `fairplay-be`로 설정하고, `.env`에는 따옴표나 `export` 없이 `KEY=value` 형식으로 입력하세요.
IDE 또는 운영체제의 환경 변수가 있으면 `.env`보다 우선합니다. 설정 변경 후에는 백엔드를 재시작하세요.

```bash
./gradlew bootRun
```

기본 서버 주소는 `http://localhost:8080`입니다. 포트를 변경하려면
`SERVER_PORT` 환경 변수를 설정하세요.

## 테스트

Java 21과 별도 로컬 PostgreSQL 테스트 DB가 필요합니다.
Google 서버 호출은 대체하며 실제 Google 계정이나 클라이언트 비밀키는 필요하지 않습니다.

```bash
FAIRPLAY_TEST_DB_URL=jdbc:postgresql://localhost:5432/fairplay_test \
FAIRPLAY_TEST_DB_USERNAME=fairplay_test \
FAIRPLAY_TEST_DB_PASSWORD=test-password \
./gradlew test
```

테스트가 사용자·세션 데이터를 삭제하므로 반드시 개발 DB와 분리된 테스트 전용 DB를 지정하세요.

테스트는 Flyway 마이그레이션, Google ID 토큰의 실제 RSA 서명 검증, 동시 가입, 세션 교체·만료·로그아웃, CSRF 및 CORS를 확인합니다.
실제 Google 팝업 로그인은 아래 설정 후 프론트엔드에서 별도로 확인해야 합니다.

### 전체 사용자 흐름 통합 검증

`UserJourneyIntegrationTest`는 임의 포트의 실제 HTTP 서버에서 로그인으로 발급된 세션 쿠키와 CSRF 토큰을 사용합니다. 스페이스 생성·초대·팀 신청과 승인, 작업·개인 수행 설명·TEXT/FILE 산출물, 선택 AI 검토, 직접 완료·재수정·재완료, MID/FINAL 제출과 마감, 관리자 조회·리포트 생성·공개를 순서대로 검증합니다. 별도 시나리오는 후임 리더 지정 탈퇴와 전원 동의 팀 삭제·파일 교체/정리를 확인합니다.

```bash
FAIRPLAY_TEST_DB_URL=jdbc:postgresql://localhost:5432/fairplay_test \
FAIRPLAY_TEST_DB_USERNAME=fairplay_test \
FAIRPLAY_TEST_DB_PASSWORD=test-password \
./gradlew test --tests com.fairplay.journey.UserJourneyIntegrationTest
```

사용자·팀·작업·평가는 API 요청으로 생성하며 테스트 전용 임시 디렉터리에 파일을 저장하고 종료 후 제거합니다. Google 인증 응답과 AI 모델 응답만 대체하므로 외부 API 비용이 발생하지 않습니다. 업무 시각은 테스트 시계로 이동하고 AI 처리·회차 마감·파일 정리 워커를 직접 실행합니다. 실제 Google 팝업, 실모델 피드백, 워커의 운영 주기, 프론트 화면과 배포 서버는 이 검증에 포함하지 않습니다.

## 인증 구조

Google Identity Services의 **팝업 authorization code 방식**을 사용합니다.
프론트엔드가 받은 코드를 백엔드가 Google 토큰으로 교환하고, 검증한 `sub`로 사용자를 생성하거나 갱신합니다.
이후 인증은 `FAIRPLAY_SESSION` HttpOnly 쿠키와 PostgreSQL 세션으로 처리합니다. 자체 JWT와 Redis는 사용하지 않습니다.

- 사용자 필드: `id`, `googleSubject`, `email`, `name`, `createdAt`, `updatedAt`, `lastLoginAt`
- `googleSubject`는 이메일과 별개인 고유 문자열입니다. 같은 계정은 이메일이 바뀌어도 같은 사용자로 유지됩니다.
- 프로필 이미지와 Google access/refresh token은 저장하거나 API 응답에 포함하지 않습니다.
- 세션에는 로컬 사용자 ID와 권한을 저장합니다. `/api/me`는 DB에서 최신 프로필을 조회합니다.
- 로그아웃은 현재 세션만 종료합니다. Google 계정 자체의 로그아웃이나 연결 해제는 수행하지 않습니다.

## 환경 설정

| 환경변수 | 설명 | 기본값 |
| --- | --- | --- |
| `DB_URL` | PostgreSQL JDBC URL | `jdbc:postgresql://localhost:5432/fairplay` |
| `DB_USERNAME` | DB 사용자 | `fairplay` |
| `DB_PASSWORD` | DB 비밀번호 | 필수 |
| `GOOGLE_CLIENT_ID` | 웹 애플리케이션 OAuth 클라이언트 ID | 필수 |
| `GOOGLE_CLIENT_SECRET` | Google 클라이언트 비밀키, 백엔드에서만 사용 | 필수 |
| `FRONTEND_ORIGIN` | 쿠키를 포함한 CORS 요청을 허용할 정확한 origin. `https://fairplay-fe.vercel.app`은 이 설정과 함께 항상 허용 | `http://localhost:5173` |
| `GOOGLE_REDIRECT_URI` | 팝업을 실행한 페이지의 origin | `http://localhost:5173` |
| `SESSION_TIMEOUT` | 미사용 세션 만료 시간 | `30m` |
| `SESSION_COOKIE_SECURE` | HTTPS에서만 쿠키 전송 | `true` |
| `SESSION_COOKIE_SAME_SITE` | 세션 쿠키 SameSite | `lax` |
| `SERVER_PORT` | API 서버 포트 | `8080` |
| `DELIVERABLE_STORAGE_ROOT` | 산출물 비공개 저장 디렉터리. 운영에서는 전용 EBS 절대 경로 지정 | `./var/deliverables` |
| `AI_REVIEW_ENABLED` | 선택 AI 검토 실행 허용. 새 피드백의 실모델 검증 후 활성화 | `false` |
| `OPENAI_API_KEY` | 검토 활성화 시 필요한 OpenAI 키. 서버에서만 보관 | 비활성화 시 불필요 |
| `AI_REVIEW_MODEL` | 검토 모델 | `gpt-6-luna` |
| `AI_REVIEW_SUPPORTED_EXTENSIONS` | 원본 입력의 실모델 검증을 마친 파일 확장자를 쉼표로 구분. TEXT 본문에는 적용하지 않음 | 빈 목록 |
| `AI_REVIEW_MAX_DELIVERABLES` | 작업에 연결된 검토 대상 수의 상한 | `10` |
| `AI_REVIEW_MAX_INPUT_BYTES` | TEXT UTF-8 본문과 파일 원본의 합계 바이트 상한 | `10485760` |
| `AI_REVIEW_REQUEST_TIMEOUT` | 모델 호출 제한 시간 | `60s` |
| `AI_REVIEW_EXECUTION_TIMEOUT` | 접수부터 대기·준비·호출을 포함한 전체 제한 시간 | `180s` |
| `AI_REVIEW_NEW_RUN_INTERVAL` | 작업별 새 실행 접수 간격 | `60s` |
| `OPENAI_REVIEW_MAX_OUTPUT_TOKENS` | 추론을 포함한 모델 출력 토큰 상한 | `8192` |

로컬 HTTP 개발에서는 `SESSION_COOKIE_SECURE=false`로 설정합니다. 운영에서는 HTTPS와 `true`를 사용합니다.
프론트엔드와 API가 서로 다른 사이트라면 `SameSite=none`과 `Secure=true`가 필요하며, 브라우저의 제3자 쿠키 제한을 고려해야 합니다.
프론트엔드와 API를 같은 사이트에 배포하면 이 제약을 줄일 수 있습니다.
리버스 프록시 사용 시 프록시의 HTTPS 및 전달 헤더 설정도 배포 환경에 맞춰 구성하세요.

## Google Console 설정

1. Google Cloud 프로젝트에서 OAuth 동의 화면과 테스트 사용자를 설정합니다.
2. **웹 애플리케이션** 유형의 OAuth 클라이언트를 생성합니다.
3. 승인된 JavaScript 원본에 프론트엔드 origin을 등록합니다. 로컬 예시는 `http://localhost:5173`입니다.
4. 백엔드에 클라이언트 ID·비밀키를 설정하고 프론트엔드에는 클라이언트 ID만 전달합니다.
5. `GOOGLE_REDIRECT_URI`는 팝업을 실행하는 프론트엔드 origin과 맞춥니다. 예: `https://app.example.com`.

이 구현은 `ux_mode: 'popup'` 전용입니다. `postmessage`나 백엔드의 `/api/auth/google` 주소를 redirect URI로 사용하지 않습니다.
Google의 [팝업 코드 교환 안내](https://developers.google.com/identity/oauth2/web/guides/use-code-model)에 따라 호출 페이지의 origin을 사용합니다.
리다이렉트 UX를 도입하려면 callback 및 OAuth state 검증을 별도로 설계해야 합니다.

## API

### `GET /api/auth/csrf`

비로그인 상태에서도 호출할 수 있습니다. 세션 쿠키와 CSRF 토큰을 발급하며 응답은 캐시하지 않습니다.

```json
{
  "headerName": "X-CSRF-TOKEN",
  "token": "csrf-token"
}
```

로그인·로그아웃 요청에 반환된 이름의 헤더로 토큰을 전송합니다.
**로그인 성공 후에는 기존 토큰이 폐기되므로 다시 발급받아야 합니다.** 로그아웃 후 다음 로그인 전에도 새로 발급받습니다.

### `POST /api/auth/google`

`Content-Type: application/json`, 세션 쿠키 및 CSRF 헤더가 필요합니다.

```json
{ "code": "google-authorization-code" }
```

성공 시 `200 OK`와 새 세션 쿠키를 반환합니다. 아래 사용자 응답은 `/api/me`와 동일합니다.

```json
{
  "id": "c28f30ac-4372-4c40-967c-5363b48f57a9",
  "email": "user@example.com",
  "name": "사용자"
}
```

### `POST /api/auth/logout`

세션 쿠키 및 CSRF 헤더를 전송합니다. 성공 시 본문 없는 `204 No Content`를 반환하고 쿠키를 제거합니다.
이미 비로그인 상태여도 `/api/auth/csrf`에서 받은 유효한 토큰을 보내면 `204`를 반환합니다.

### `GET /api/me`

세션 쿠키를 전송하면 사용자 정보를 반환합니다. 로그인하지 않았거나 세션이 만료되면 `401`을 반환합니다.

### 오류 응답

```json
{ "code": "UNAUTHORIZED", "message": "로그인이 필요합니다." }
```

| HTTP 상태 | 코드 | 의미 |
| --- | --- | --- |
| 400 | `INVALID_REQUEST` | 누락·빈 코드 또는 잘못된 JSON |
| 401 | `UNAUTHORIZED` | 비로그인·세션 만료·삭제된 사용자 |
| 401 | `GOOGLE_AUTH_FAILED` | 유효하지 않은 코드 또는 Google ID 토큰 |
| 403 | `INVALID_CSRF_TOKEN` | CSRF 토큰 누락·불일치 |
| 403 | `FORBIDDEN` | 접근 권한 없음 |
| 502 | `GOOGLE_UPSTREAM_ERROR` | Google 연동 설정 또는 응답 오류 |
| 503 | `GOOGLE_UNAVAILABLE` | Google 통신 장애·요청 제한·검증 키 조회 실패 |

CORS 단계에서 거절된 요청은 브라우저에 응답 본문이 노출되지 않을 수 있습니다.
인증 코드·토큰·비밀키는 로그에 기록하지 마세요.

## 프론트엔드 연동 예제

Google 클라이언트 라이브러리 `https://accounts.google.com/gsi/client`를 로드한 후 실행합니다.
모든 API 요청에 `credentials: 'include'`를 지정해야 쿠키가 전달됩니다.

```javascript
const API = 'http://localhost:8080/api';
let csrf;

async function api(path, options = {}) {
  const response = await fetch(`${API}${path}`, { ...options, credentials: 'include' });
  if (!response.ok) throw new Error(`API 요청 실패: ${response.status}`);
  return response.status === 204 ? undefined : response.json();
}

async function refreshCsrf() {
  csrf = await api('/auth/csrf');
}

const client = google.accounts.oauth2.initCodeClient({
  client_id: 'YOUR_GOOGLE_CLIENT_ID',
  scope: 'openid email profile',
  ux_mode: 'popup',
  callback: async (result) => {
    if (!result.code) return;
    try {
      await refreshCsrf();
      const user = await api('/auth/google', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', [csrf.headerName]: csrf.token },
        body: JSON.stringify({ code: result.code }),
      });
      await refreshCsrf(); // 로그인으로 기존 CSRF 토큰이 폐기됨
      // user로 로그인 화면 상태 갱신
    } catch (error) {
      // 사용자에게 로그인 재시도 안내. 이미 사용한 코드를 자동 재전송하지 않음.
    }
  },
});

// 로그인 버튼의 클릭 핸들러에서 호출: client.requestCode()

async function logout() {
  await refreshCsrf();
  await api('/auth/logout', { method: 'POST', headers: { [csrf.headerName]: csrf.token } });
  csrf = undefined;
}

async function loadMe() {
  return api('/me');
}
```

## DB 마이그레이션과 세션 관리

- Flyway가 시작 시 `V1__create_users.sql`, `V2__create_sessions.sql`을 순서대로 적용합니다.
- Hibernate는 `ddl-auto=validate`로 스키마를 확인하며 Spring Session의 자동 테이블 생성은 비활성화합니다.
- 이미 적용된 마이그레이션 파일은 수정하지 않고 `V3__...sql`처럼 새 파일을 추가합니다.
- 기본 세션 만료는 30분 미사용 기준이며, 만료 세션 정리는 1분마다 실행됩니다. 정리 전에도 만료 세션은 인증에 사용할 수 없습니다.
- 여러 서버는 같은 PostgreSQL 세션 테이블과 동일한 쿠키·인증 설정을 공유해야 합니다.
- 운영 DB 연결 계정에는 Flyway 실행에 필요한 테이블 생성·변경 권한이 있어야 합니다. 배포 체계가 확장되면 마이그레이션 전용 계정을 분리할 수 있습니다.

## 공통 API 계약 — 1단계

개발 기준은 [Notion API 명세서](https://app.notion.com/p/3e221f76795a81c28eaac92a0350cee6)와
[공통 DTO·JSON 계약](https://app.notion.com/p/3ee21f76795a8112a656f7e5f258c315)입니다.
이번 단계는 기존 인증·스페이스·팀·작업 API의 기반 정비이며, 목표 DTO 전체 구현과 구분합니다.

- 성공 응답은 객체 또는 배열 자체이며, 204 응답에는 본문이 없습니다.
- 오류는 `code`/`message` 객체입니다. 잘못된 JSON·DTO·경로 ID는 400 `INVALID_REQUEST`,
  소속·역할 권한 부족은 403 `FORBIDDEN`, 없는 리소스는 404, 중복 가입·처리 충돌은 409입니다.
- 스페이스 MANAGER 권한과 승인된 팀원·팀리더 권한은 각각 해당 멤버십으로 확인합니다.
  스페이스 관리자라는 이유만으로 팀 작업 권한을 받지 않습니다.
- 모든 업무 일시는 한국 시간(KST)의 `LocalDateTime`을 사용합니다. 요청·응답은
  `2026-10-03T09:00:00`처럼 Z/오프셋 없는 ISO 8601 문자열입니다. 날짜 전용 값은 `LocalDate`입니다.
  Z/오프셋을 포함한 일시, 숫자 타임스탬프는400 `INVALID_REQUEST`이며 nullable 필드는 JSON null을 유지합니다.
- 서버 시계와 PostgreSQL 연결은 `Asia/Seoul`, 업무 DB 컬럼은 `timestamp without time zone`입니다.
  JVM/브라우저 기본 시간대와 무관하게 한국 시간으로 처리합니다. 프론트는 입력 시각을 그대로 전송하고
  마감 비교 등 epoch가 필요한 경계에서만 한국 일시로 해석합니다.
- V34는 기존 절대 시각 컬럼과 리포트 스냅샷을 같은 순간의 한국 일시로 변환합니다.
  종일 일정은 선택 날짜를 보존하고 시간 일정의 다중 날짜·주간 요일·반복 종료일을 새 기준에 맞춥니다.
  epoch 기반 세션 시각과 외부 인증 토큰의 절대 시각은 바꾸지 않습니다.
  API 형식이 변경되므로 백엔드·프론트 배포를 함께 맞춰야 합니다.
- 허용 Origin에서 GET·POST·PATCH·PUT·DELETE·OPTIONS를 사용할 수 있습니다. PUT·DELETE도 동일한 세션·CSRF 규칙을 적용합니다.
- 작업 PATCH에서 생략한 필드는 유지하고, 입력한 제목·설명은 빈 문자열을 허용하지 않습니다.
  담당자 교체는 유지자의 수행 설명을 보존하고 신규 담당자는 초기화하며 제외자는 제거합니다. 하나의 트랜잭션으로 처리합니다.

스페이스·팀의 후속 계약은 아래 2단계에 구현했습니다. 작업 계약은 아래 3단계에 구현했습니다.
작업·산출물·개인 수행 설명과 평가 회차의 구성 동결을 연동합니다.
PUT·DELETE의 CORS 허용이 해당 업무 API 구현을 의미하지는 않습니다.

통합 테스트는 각 테스트 전후에 테스트 DB의 스페이스·팀·작업·사용자·세션 데이터를 정리합니다.
신규 DB와 기존 V33 DB에서 V34 적용, 한국 일시·null·스냅샷·종일 날짜 보존을 별도로 확인합니다.
## 스페이스·팀 계약 — 2단계

신규 경로는 다음과 같습니다. 읽기 요청은 사용자 세션, 기간 변경은 해당 MANAGER의 세션과 CSRF 토큰이 필요합니다.

| 경로 | 권한 |
| --- | --- |
| `GET /api/spaces/{spaceId}` | 스페이스 회원 |
| `PATCH /api/spaces/{spaceId}/team-building-period` | 스페이스 MANAGER |
| `GET /api/teams/{teamId}` | 해당 스페이스 회원 |
| `GET /api/teams/{teamId}/members` | 해당 팀 APPROVED 또는 스페이스 MANAGER |
| `GET /api/teams/{teamId}/applications?status=PENDING` | 해당 팀리더, PENDING/APPROVED/REJECTED 필터 |

- 스페이스 생성 요청·응답과 DB의 `status=PUBLIC/PRIVATE`를 제거했습니다.
  생성 요청에는 팀빌딩 기간을 받지 않으며, 생성 직후 기간은 null이고 상태는 `NOT_CONFIGURED`입니다.
  생성 후 MANAGER가 원하는 때 기간 설정 API로 `teamBuildingOpensAt`/`teamBuildingClosesAt`을 지정합니다.
  프로젝트 시작 전 팀빌딩도 허용합니다. 응답에는 기간 상태·가입 잠금 시각·버전·생성/수정 시각이 포함됩니다.
- 내 스페이스 목록은 이름·설명·기간·역할·가입 시각을 포함하며 joinedAt DESC, spaceId DESC로 정렬합니다.
  팀 목록은 createdAt DESC, id DESC, 신청 목록은 requestedAt DESC, id DESC입니다.
- 팀빌딩은 시작 시각 포함·종료 시각 제외입니다. 미설정은 `TEAM_BUILDING_NOT_CONFIGURED`,
  시작 전/종료 후는 `TEAM_BUILDING_CLOSED`, 잠금 상태는 `MEMBERSHIP_LOCKED`(각 409)입니다.
  이 기간은 신규 팀 생성에 적용합니다. 기존 팀의 신청·승인은 중간 평가 대상 확정과 함께 기록되는
  `membershipLockedAt`까지 가능합니다. 신청 취소와 거절은 구성 잠금 이후에도 가능합니다.
  생성·신청·승인은 스페이스 행 잠금 아래 권한과 한 팀 소속·한 대기 신청 조건을 다시 확인합니다.
- 신규 팀을 만들 수 없는 기간에는 스페이스의 마지막 팀 삭제 요청과 최종 삭제가
  `409 LAST_TEAM_DELETION_NOT_ALLOWED`로 제한됩니다.
  REJECTED 재신청은 같은 행을 PENDING으로 바꾸고 requestedAt을 갱신하며 decidedAt을 비웁니다.
- 기간 변경은 required `expectedVersion`(0 이상), 시작 < 종료, 종료 > 현재를 검사합니다.
  nullable 기간 제거는 제공하지 않습니다. 버전과 updatedAt 변경 및 감사 기록을 같은 트랜잭션으로 저장합니다.
- 코드 발급·재발급·조회는 `{spaceId,code,createdAt,expiresAt}`로 통일했습니다.
  가입은 **200 SpaceResponse**를 반환하며 생성·상세·팀빌딩 기간 변경과 동일한 13개 필드를 사용합니다.
  응답의 `id`는 스페이스 ID, `myRole`은 가입자의 역할입니다. `joinedAt`은 내 스페이스 목록에서 제공합니다.
  입력은 대문자 16진수 8자리이며 공백 제거·자동 대문자 변환을 하지 않습니다.
- 스페이스당 현재 코드 하나를 DB 제약으로 보장합니다. 발급·재발급·철회·가입은 같은 스페이스 잠금으로 처리하고,
  가입은 잠금을 얻은 뒤 코드를 다시 조회합니다. 전역 코드 충돌은 트랜잭션을 중단하지 않는 INSERT로 재생성합니다.
  철회는 완전삭제·반복 204이며 철회 이력과 코드 원문 감사 기록을 남기지 않습니다.
- 팀 상세의 canApply/canCreateTask와 신청 목록의 canApprove는 화면 안내입니다. 변경 API에서 권한·기간·소속을 다시 검사합니다.
  팀원·신청 목록에는 이메일·Google subject를 포함하지 않습니다. MANAGER가 팀리더의 신청 목록·승인 권한을 대신 받지 않습니다.
- 승인된 팀원은 `GET /api/teams/{teamId}/members/me/leave-preview`에서 탈퇴 제한 사유,
  후임 리더 필요 여부, 인계 후보, 미완료 담당 작업, 완료 담당 작업 수를 조회할 수 있습니다.
  `DELETE /api/teams/{teamId}/members/me`는 리더에게 `nextLeaderId`, 미완료 작업이 있는 경우
  `handoffToUserId`를 쿼리로 받습니다. 미완료 작업 전부를 선택한 승인 팀원에게 인계하고,
  이미 공동 담당자라면 기존 배분에 이관분을 합산합니다. 산출물과 작성자 기록은 유지합니다.
  팀 구성 잠금과 마지막 팀원 제약을 실행 시 다시 확인합니다. 완료 작업의 담당·배분·수행 설명은
  유지하며 탈퇴 당시 담당 기록을 감사 로그에 저장합니다. 탈퇴자가 포함된 완료 작업을 수정 중으로
  전환할 때는 리더나 현재 담당자가 승인된 팀원 배분(`assignees`)을 함께 보내야 합니다.
  리포트는 중간 평가 확정 멤버만 채점하고 팀 수행량에는 완료 작업 전체의 배분을 포함합니다.
- 감사 로그는 기간 변경·팀 신청 결정의 변경 필드와 식별자만 저장합니다. 기록 실패 시 업무 변경도 롤백합니다.
  회차/리포트 감사 기록과 180일 자동 정리는 운영 구현 단계에 남아 있습니다. 작업 감사는 아래 3단계에 구현했습니다.

### 기존 데이터 이전과 후속 연동

V8은 기존 팀·회원·신청을 유지하고 기존 스페이스의 팀빌딩 기간은 미설정으로 둡니다.
기존 팀도 신규 가입을 받으려면 MANAGER가 먼저 기간을 설정해야 합니다.
생성 시각은 생성자의 가입 시각 → 최초 회원 가입 시각 → 마이그레이션 시각 순으로 보정하며
과거의 정확한 수정 시각은 없으므로 updatedAt은 보정된 createdAt으로 시작합니다.
기존 스페이스에 여러 코드가 있으면 createdAt DESC, id DESC의 최신 하나만 남기고 나머지를 완전삭제합니다.

첫 MID OPEN의 membershipLockedAt 설정·space version 증가·최소 2명 검증 및
DRAFT MID 일정과 팀빌딩 기간의 충돌 검사는 **평가 회차 도메인 구현 단계**에 연결합니다.
현재는 저장된 membershipLockedAt에 따른 변경 차단까지 구현했습니다.
작업 완료·재수정은 아래 작업 도메인 계약을 따릅니다.
외부 ERD 변경·운영 DB 이전·EC2 배포는 이번 작업에 포함하지 않습니다.

### 검증

Docker 없이 별도 로컬 PostgreSQL에서 전체 테스트와 bootJar를 실행합니다.
SpaceTeamBuildingIntegrationTest는 고정 시각의 기간 경계·권한·재신청·감사 롤백·동시 발급/가입/승인을 검증합니다.
SpaceTeamHttpIntegrationTest는 실제 HTTP 서버에서 쿠키·CSRF·PostgreSQL 세션을 이용한
스페이스 생성·참여 → 팀 신청·승인 → 신규 조회·기간 변경 → 코드 철회·로그아웃 흐름을 확인합니다.
Google 응답은 테스트에서 대체하며 실제 계정 로그인과 운영 배포 성공을 의미하지 않습니다.


## 작업 완료와 재수정

작업 상태는 `TODO`(할 일), `IN_PROGRESS`(진행 중), `DONE`(완료), `REVISING`(완료 후 수정 중)입니다.
현재 담당자는 수행 설명과 연결 산출물을 준비한 뒤 `PATCH /api/tasks/{taskId}`로 직접 완료합니다.
완료와 재수정 요청은 `expectedVersion`과 `status`만 전달합니다.

- 최초 수행: `TODO ↔ IN_PROGRESS → DONE`
- 완료 후 보완: `DONE → REVISING → DONE`
- 단독·공동 담당자 전원의 수행 설명과 연결 산출물 최소 1개가 필요합니다. AI 검토는 선택입니다.
- 완료 작업은 먼저 수정 중으로 전환한 뒤 내용을 변경합니다. 재수정 시 `completedAt`을 비우고 재완료 시 서버 시각을 기록합니다.
- 팀의 APPROVED 인원 2명 이상, FINAL 업무 마감, 팀 삭제 동결과 Task 버전을 검사합니다.
- 리더 또는 현재 담당자는 편집 가능한 작업의 내용을 수정하고, 상태 변경·완료·재수정은 현재 담당자만 수행합니다. 개별 삭제는 리더만 가능합니다.

입력·응답·오류와 상세 권한은 [작업 도메인 계약](https://app.notion.com/p/3e921f76795a81a3a97bdc080384dddf)과
[작업 완료·댓글 도메인 계약](https://app.notion.com/p/3e921f76795a81b782baeac5edde0424)을 따릅니다.
댓글 API는 아직 구현하지 않았습니다.

## 산출물 파일 저장

상세 API·권한·운영 계약은 [산출물 도메인 계약](https://app.notion.com/p/3e921f76795a810a8c7adcde4213e4d6)에 정리합니다.
V44는 산출물 분류 컬럼만 제거하며 기존 산출물 본문·파일 정보는 유지합니다. 배포 전에 프론트의 분류 입력·표시·검색 필터와 등록·수정 요청의 `category`를 함께 제거해야 합니다. 이전 요청 필드의 호환 처리는 제공하지 않습니다.
파일은 공개 정적 경로 밖에 저장하며 인증 다운로드 API로만 제공합니다. 운영에서는 `DELIVERABLE_STORAGE_ROOT`를 애플리케이션 실행 계정이 읽고 쓸 수 있는 전용 EBS 디렉터리로 설정합니다.

파일당 10 MiB·요청 12 MiB·팀 현재 원본 합계 1 GiB를 검사합니다. 신규 자료는 TEXT와 TXT/MD/PDF/DOC/DOCX/PPT/PPTX/XLS/XLSX 파일입니다. HWP/HWPX는 신규 업로드와 교체에서 400 `INVALID_DELIVERABLE_FILE`로 거절합니다.
V21에서 HWP/HWPX를 제외하고 V22에서 DOC/DOCX를 추가해 DB 파일 형식 제약도 현재 목록과 일치시킵니다. 기존 HWP/HWPX 레코드가 있는 DB는 배포 전 자료 삭제 또는 DB 초기화가 필요하며, 마이그레이션이 자료를 자동 삭제·변환하지 않습니다.
산출물 유형은 TEXT와 FILE만 지원합니다. TEXT 요청·응답 필드는 `text`이며 이전 `textOrUrl` 필드, URL 유형과 이미지 파일은 지원하지 않습니다. V16에서 본문 열을 `text`로 변경하고 현재 유형·파일 형식 제약을 적용합니다.
준비 파일은 저장 전에 `file_cleanup_jobs`에 1시간 예약하고 DB 참조가 확정되면 예약을 제거합니다. 미확정 파일과 교체·삭제 원본은 시작 5초 후부터 1분 주기로 최대 100개씩 정리하며 실패는 1분 뒤 재시도합니다. 성공한 작업 기록은 제거합니다.
DB와 파일의 일별 백업·7일 보관 및 실제 EC2 배포는 후속 운영 단계입니다. 내용 사본은 생성하지 않습니다.
파일명·확장자·기본 시그니처·UTF-8(TXT/MD)·크기를 검사하고 MIME은 서버가 결정합니다. 파일 해시는 계산·저장·반환하지 않습니다. PDF/오피스 문서의 내부 내용은 파싱·추출·변환·렌더링하지 않습니다.
파일 교체는 내용 동일 여부를 비교하지 않고 작업 활동으로 기록합니다. 원본 저장 지원과 AI 검토 지원은 별개입니다. PDFBox 의존성은 없습니다.

## 선택 AI 검토

담당자가 완료 처리 전에 AI 검토를 선택적으로 실행하고, 전체 요약·문제/개선 제안·잘된 점·확인 한계를 참고해 산출물을 보완하는 흐름입니다.
담당자는 피드백과 근거를 확인하고 자료를 보완합니다. 현재 담당자가 최종 완료 여부를 판단합니다.

설명에 명시된 요구의 누락·위반과 자료의 오류·모순은 `ISSUE`, 선택적인 개선 방법은 `SUGGESTION`으로 제공합니다. 기준이 모호하거나 충돌하면 판단할 수 없었던 범위를 `limitations`에 적고, 자료에서 확인할 수 있는 문제는 바로 안내합니다. 설명의 실제 변경은 기존 결과를 `isCurrent=false`로 표시합니다. [합성 검증 사례와 확인 기준](evals/ai-review/README.md)은 일반 테스트와 분리해 수동 실호출에 사용합니다.

[AI 검토 도메인 계약](https://app.notion.com/p/3e921f76795a81b9b4eff5aa18ac4867),
[실행 API](https://app.notion.com/p/3f821f76795a8126ba70f02813a682dd),
[조회 API](https://app.notion.com/p/3f821f76795a81308efdd2da76c43d49)가 개발 기준입니다.

- `POST /api/tasks/{taskId}/ai-review`: 세션·CSRF 헤더와 작업 ID만 전송합니다. 현재 승인된 담당자가 TODO/IN_PROGRESS/REVISING에서 실행합니다. 새 접수는 202, 현재 처리 중이거나 완료된 결과의 재사용은 200입니다.
- `GET /api/tasks/{taskId}/ai-review`: 현재 승인된 담당자가 조회합니다. PENDING/PROCESSING에서만 폴링하고 COMPLETED/FAILED에서는 멈춥니다. 미실행은 404 `AI_REVIEW_NOT_FOUND`입니다.
- 작업마다 현재 결과 한 건을 공유합니다. 제목·설명, 연결 산출물 추가·삭제, TEXT 본문 변경·파일 교체는 같은 트랜잭션에서 `isCurrent=false`로 표시합니다. 메타데이터·가중치·배분·개인 수행 설명 변경은 검토 입력을 바꾸지 않습니다.
- 실패하거나 입력이 달라진 검토는 같은 POST로 새로 실행합니다. 자동 재시도는 없으며 새 접수 간격은 공동 담당자 전체가 공유합니다. AI 실행 중에도 자료 수정·직접 완료가 가능합니다.
- V26의 `task_ai_reviews`에서 대기 건을 가져와 한 번에 한 건 처리합니다. 외부 호출 중에는 작업 행 잠금을 유지하지 않습니다. 시간 초과·재시작으로 실패한 실행이나 교체된 실행의 늦은 응답은 저장하지 않습니다.
- 현재 워커는 **백엔드 인스턴스 하나**를 기준으로 합니다. 서버 재시작 시 PROCESSING은 REVIEW_INTERRUPTED, 제한 시간을 넘긴 실행은 REVIEW_TIMEOUT으로 종료하고 다시 호출하지 않습니다. 아직 시작하지 않은 PENDING은 전체 제한 시간 안에서 처리합니다.
- 작업 제목·설명과 모든 연결 산출물을 OpenAI Responses API에 전달합니다. TEXT는 본문, 파일은 원본 바이트이며 서버에서 파싱·변환하지 않습니다. TEXT 인용은 원문과 대조하고 파일 인용·위치는 모델의 안내로 제공합니다.

**기본값은 비활성화이며 실모델 검증은 별도입니다.** 테스트는 로컬 대체 서버로 요청·응답·실패 계약을 확인하며 OpenAI 비용이 발생하지 않습니다.
활성화하려면 키를 설정하고 새 피드백을 실모델로 검증한 뒤 `AI_REVIEW_ENABLED=true`로 재시작하세요. 파일은 TXT/MD/PDF/DOC/DOCX/PPT/PPTX/XLS/XLSX 중 **원본 검증을 마친 형식만** `AI_REVIEW_SUPPORTED_EXTENSIONS`에 등록합니다. 빈 목록에서는 TEXT 본문만 허용합니다.

원본을 전송해도 모델이 파일의 모든 내용을 읽는 것은 아닙니다. [OpenAI 파일 입력 안내](https://developers.openai.com/api/docs/guides/file-inputs)에 따르면 PDF는 텍스트와 페이지 이미지, 다른 문서는 추출 텍스트를 사용하며 PDF 외 문서의 내장 이미지·차트는 포함되지 않습니다. 스프레드시트는 시트마다 처음 최대 1,000행과 요약을 사용합니다. 이미지 중심 Office 자료나 큰 시트 전체 확인이 필요한 작업은 이 경로의 지원 범위를 벗어날 수 있습니다. 서버가 추출 누락을 검사하거나 문서를 변환하지 않으므로, 모델의 판독 실패 판단이 모든 누락을 탐지한다고 보장하지 않습니다.

FINAL `closesAt` 정각부터 AI 검토 POST는 기존 결과 재사용·수동 재실행을 포함해 `409 TASK_WORK_CLOSED`로 차단합니다. 회차의 DB 상태가 아직 OPEN이어도 실제 시각으로 검사하며, MID 마감과 스페이스 종료일은 기준으로 사용하지 않습니다. 마감 전 FINAL 일정을 수정하면 변경된 `closesAt`을 따릅니다.

접수·모델 호출 전 모두 같은 마감 조건을 확인합니다. 마감 전에 접수했지만 아직 호출하지 않은 검토는 `FAILED / REVIEW_NOT_EXECUTABLE`로 종료합니다. 이미 모델 호출을 시작한 검토는 기존 시간 제한·결과 검증 안에서 저장하며, 마감 후에도 기존 권한으로 GET 조회할 수 있습니다. FINAL 회차가 없으면 기존 작업 상태·팀 구성·팀 삭제 동결 조건만 적용합니다.

피드백은 `findings(type,title,description,action,requirementQuote,references)`를 사용하며 모델이 판단한 순서를 유지합니다. `strengths`는 구체적으로 유지할 가치와 자료 근거가 있을 때만 제공합니다. 작업 설명의 직접 인용은 실제 설명과 대조하고, 각 근거는 quote/observation 중 정확히 하나를 사용합니다. 자료 근거 없는 ISSUE는 실제 요구 인용이 필요하지만 SUGGESTION의 빈 근거 배열은 허용합니다. 구조·인용 검증은 의미적 정확성의 보장이 아닙니다.

`reviewedSources`의 자료명·유형·버전은 서버가 실제 읽은 입력에서 저장합니다. `completedAt`은 피드백 저장 완료 시각이며 입력 변경으로 `updatedAt`이 바뀌어도 유지합니다. 이름만 변경하면 기존 내용 검토는 재사용하지만 검토 당시 자료 정보는 덮어쓰지 않습니다. 프론트는 현재 자료와 검토 당시 버전이 다를 수 있음을 안내하고 자료 조회 시 현재 권한을 다시 확인해야 합니다.

V45는 기존 결과의 보완점만 새 findings로 옮기고 isCurrent=false로 표시합니다. 과거 완료 시각과 자료명·버전은 추정하지 않아 `completedAt=null`, `reviewedSources=[]`입니다. 기존 대기/처리 중 요청은 REVIEW_INTERRUPTED로 종료합니다. 입력이 바뀌지 않은 현재 결과만 재사용하며 새 POST는 기존 간격·권한·상태 제한을 따릅니다. 검토 지침은 한 종류만 사용하고 별도의 정책 버전을 저장하지 않습니다. 이후 지침을 크게 바꾸면 기존 결과를 무효화합니다. 이전 응답을 위한 자바 호환 분기는 두지 않습니다. 프론트도 기존 보완 항목 대신 findings와 검토 시점/자료 표시를 연동해야 합니다.

## 팀 자료 질문·검색 준비

[RAG 도메인 계약](https://app.notion.com/p/40121f76795a81eba173cd887ffec654)을 기준으로 현재 승인된 팀원이 팀 자료에 질문할 수 있습니다. 스페이스 MANAGER 역할만으로는 사용할 수 없습니다. AI 검토·작업 완료·기여도 산정과 독립적입니다.

- `POST /api/teams/{teamId}/rag/questions`: 세션·CSRF와 `{"question":"전체 예산은 얼마인가요?"}`를 전송합니다. 답변·원문 인용·줄 범위를 동기로 반환합니다. 모델이 답을 확인하지 못하면 답변 불가로 안내하며, 통신 실패와 구분합니다.
- `GET /api/teams/{teamId}/rag/index-status`: 세션으로 팀 전체 상태 개수와 산출물별 준비 상태를 조회합니다. `page=0`, `size=20`이 기본이며 최대100건입니다. 비활성 상태에서도 조회할 수 있습니다.
- `GET /api/teams/{teamId}/rag/sources/{deliverableId}?expectedVersion={deliverableVersion}`: [원문 조회 계약](https://app.notion.com/p/40221f76795a816abae9c27d5030d7b6)에 따라 현재 버전의 정규화한 전체 TEXT·TXT·MD 원문을 반환합니다. RAG 비활성화·키 미설정·검색 준비 상태와 독립적이며 모델을 호출하지 않습니다. 사용자 재처리 API는 제공하지 않습니다.
- TEXT 본문·UTF-8 TXT/MD를 검색 준비합니다. 등록·수정과 예약은 같은 트랜잭션에서 처리하고 외부 임베딩은 잠금 밖에서 호출합니다. 수정 전 청크·삭제 자료·다른 팀 문서는 검색에서 제외하며, 생성 후에도 모든 전달 자료의 현재 버전·권한을 재검사합니다.
- 청크는 제목·인접 문단·코드 문맥을 논리 절로 묶은 뒤 최대700자, 같은 절 안에서 최대100자 겹침으로 나눕니다. 긴 절은 700자 상한 안의 후반부(350자 이후)에서 문단 끝을 우선하고, 일반 글은 문장 경계·단어 시작 순으로 끝을 선택합니다. 다음 시작은 직전 끝의 최대100자 안에서 문장 시작·단어 시작을 우선하며, 경계가 없으면 중첩 없이 이어갑니다. 한 문장·단어가 상한을 넘으면 문자 경계로 자릅니다. 문장 경계는 Java 한국어 BreakIterator로 판별하므로 모든 약어·표현을 완벽하게 구분하지는 않습니다. 코드 울타리·파이프가 있는 행·들여쓴 코드 형태에는 이 일반 글 규칙을 적용하지 않습니다. 유니코드 문자·원문 줄 위치는 보존합니다. 검색용 임베딩에는 자료 제목과 제한된 TEXT·MD 제목 경로를 추가합니다. TEXT·MD는 뒤쪽 청크에도 인식한 절 제목 경로를 유지하고 검색·재순위화와 응답 `headingPath`에 제공합니다. 제목이 없는 TEXT와 TXT의 경로는 빈 배열입니다. 기존 READY 자료는 코드 배포만으로 재구성되지 않으므로 운영 반영 시 별도 재준비가 필요합니다. [비교 결과와 적용 범위](verification/rag-chunking/RESULTS.md)를 참고하세요.
- 검색은 팀·권한·현재 원문·READY 조건을 먼저 적용하고, 완전히 같은 본문을 그룹으로 묶은 뒤 벡터·키워드 경로마다 고유 본문 그룹 최대20개를 찾습니다. 벡터는 그룹의 최소 거리, 키워드는 서로 다른 핵심어 일치 수와 최소 거리를 사용합니다. 한국어는 각 출처의 제목·제목 경로·본문을 함께 검사하고 그룹에서는 한 출처의 최댓값을 사용합니다. 다른 문서의 제목에서 맞은 단어를 합산하지 않습니다. 기존 영문 식별자 본문 일치 수와 한국어 일치 수를 한 키워드 순위로 통합합니다. 두 경로의 후보 합집합을 모델 재순위화해 최대5개 본문을 선택합니다. 복사본 수만으로 순위가 올라가지 않습니다. 공백·수치·조건·부정 표현이 다른 본문은 합치지 않으며 거리 제한은 벡터 경로에만 적용합니다.
- 질문에서 Nori 10.5.2의 MIXED 분석으로 일반명사·고유명사 중 한글2~100자 핵심어를 등장 순서대로 최대5개 추출합니다. 질문 표현·불용어·중복을 제외하며, 복합어 원형과 구성 단어를 각각 점수에 더하지 않습니다. 복합어는 원형이 일치하거나 유효한 구성 단어 전부가 같은 출처에 있을 때 한 번만 일치합니다. 일부 구성 단어가 한 글자·불용어여서 제외되면 나머지만으로 복합어를 일치시키지 않습니다. 기존 영문 명칭·식별자·코드·약어 최대5개 추출은 유지합니다. 따옴표는 별도 검색 문법이 아니며, 한국어가 없으면 영문·벡터 검색을 유지하고 둘 다 없으면 벡터 경로만 사용합니다. 사용자 사전·동의어·오타 교정·AI 검색어 추출·제목 가중치는 추가하지 않습니다. 검색 일치는 답변 가능 여부를 보장하지 않습니다.
- 재순위화는 gpt-6-luna(reasoning none, store=false)를 한 번 호출해 전달된 그룹 ID 중 정확히 min(5,후보수)개를 선택합니다. 키워드 우선 선택·전환 설정·실패 시 대체 전략은 제공하지 않습니다. 시간 초과·잘못된 ID·중복·개수 불일치는 기존 RAG 오류로 반환합니다. 후보가 없으면 재순위화·답변을 호출하지 않습니다.
- 후보 입력은 고정 지침·스키마·질문·본문·제목/경로를 합쳐 O200K_BASE 추정12,000토큰 및 UTF-8 64 KiB 이하입니다. 추정치는 모델의 실제 과금 토큰과 같다고 보장하지 않습니다. 키워드·벡터의 상위 순위를 번갈아 배치하고, 한도를 넘는 그룹은 원문을 자르지 않고 통째로 제외합니다. 그룹당 문서별 출처 최대5개는 유지하며 후보0개면413 RAG_CONTEXT_TOO_LARGE입니다. 최종 답변 입력의 본문5000자·32 KiB·출처20개 상한과 별개입니다. 재순위화에 전달한 모든 출처는 호출 전후 및 답변 반환 전에 현재 권한·존재·버전을 확인합니다.
- 질문 전체45초 안에서 임베딩10초·재순위화10초·답변30초를 각각 남은 시간으로 제한합니다. 질문당 임베딩·재순위화·답변은 각각 최대1회이며 자동 재시도하지 않습니다. 재순위화 전략 변경만으로 재색인이 필요하지 않지만, 이번 일반 글 경계 변경은 해당 기존 자료를, TEXT 제목 경로 변경은 기존 TEXT를 같은 원문 버전으로 재준비해야 청크 경로·벡터·한국어 문맥 토큰에 적용됩니다. 이 재준비에는 임베딩 비용이 발생합니다.
- 모델 입력은 본문 그룹과 개별 출처를 분리합니다. 본문은 그룹마다 한 번만 전달하고 각 문서의 ID·version·제목·제목 경로·줄 위치를 보존합니다. 그룹별 출처는 문서마다 한국어 일치 수·최소 거리·청크 순번으로 대표 위치를 정하고, 서로 다른 문서의 대표를 먼저 선택한 뒤 남는 자리에 문서별 두 번째·세 번째 위치를 차례로 배분합니다. 같은 차례의 위치는 한국어 일치 수 내림차순·거리·산출물 ID·청크 순번으로 정해 검색에 기여한 문서의 출처를 우선하며 그룹당 최대5개, 전체 최대20개를 유지합니다. 모델 입력은 그룹마다 첫 출처를 우선 확보하고, 다른 문서의 대표 출처를 그룹별로 순환하며 추가한 뒤 반복 위치를 같은 방식으로 추가합니다. 본문 합계5,000자·전체 입력32 KiB를 넘지 않도록 제한하므로 한도보다 문서가 많거나 메타데이터가 크면 일부 대표도 생략될 수 있습니다. 생략된 출처가 있으면 모델 입력의 `sourcesTruncated`로 알리며 전체 목록으로 간주하지 않습니다. 모델은 그룹 ID가 아닌 개별 문서의 `sourceId`를 인용하며 인용문은 제목이 아닌 해당 본문에서 검증합니다. 실제로 인용한 본문 그룹의 전달 출처가 생략됐으면 서버가 `limitations` 맨 앞에 일부 출처 안내를 보장합니다. 인용하지 않은 그룹의 생략만으로 안내하지 않습니다. 모델의 추가 확인 사항은 최대4개로 받아 서버 안내 최대1개와 함께 응답 최대5개를 유지하며, 모델의 한계를 삭제하지 않습니다. 근거 없는 응답은 기존처럼 빈 배열입니다. 외부 `references` 응답과 인용 최대5개를 유지하고 실제 전달한 모든 출처의 권한·현재 버전을 생성 전후에 확인합니다.
- V36은 기존 청크에 한국어 본문·문맥 토큰 배열과 분석 규칙 버전을 추가합니다. 원문·저장 청크·벡터·줄 위치는 유지하며 재임베딩하지 않습니다. `RAG_ENABLED=true`이면 토큰 재구축을 기본1초 간격으로 최대32청크씩 처리하고 `app.rag.keyword-poll-delay`로 간격을 조정할 수 있습니다. 분석은 잠금 밖에서 수행하고 현재 원문·현재 청크·READY 상태에만 저장합니다. 재구축 전 자료는 벡터·영문 검색을 유지하고 한국어 일치는 토큰 준비 후 적용합니다. 질문용5개 제한을 문서 토큰에 적용하지 않으며 외부 모델 호출·사용자 재처리 API·원문 버전 변경은 없습니다.
- `answerable=true`는 질문 대상에 직접 해당하는 사실·명시 상태로 안내할 내용이 있다는 뜻이며, 실제 값이나 실시간 현황의 확정을 뜻하지 않습니다. 원문에 적힌 미정·미지정·미확인 상태도 인용과 함께 답할 수 있습니다. 상태와 한계가 본문에서 명확하면 같은 설명을 반드시 `limitations`로 옮기거나 중복하지 않습니다. 나머지 미확인 대상·값·비교 범위는 추가 확인 사항으로 제공합니다. 미확인을 미확정으로 바꾸거나 미지급·미실행에서0원·0회를 만들어내지 않으며, 계획·과거 기록으로 현재 실제 값을 대신하지 않습니다. 직접 해당하는 사실·명시 상태가 없으면 표준 `NO_EVIDENCE`와 빈 배열입니다. 내부 `answers` 최대5항목·`unanswered` 최대4항목과 공개 DTO·답변 생성1회는 유지합니다. 일반 지침만으로 특정 항목·필드의 허용·금지 규칙을 단정하지 않으며 직접 근거가 없는 대상은 미확인으로 안내합니다. 서버는 모든 항목의 출처·원문을 검증하고 답변을 빈 줄로 연결하며, 합계4,000자·고유 인용5개·서버 출처 생략 안내 포함 한계5개를 유지합니다. 인용 검증이 의미 정답을 보장하지는 않습니다. 평가에서는 사실 오류·정보 누락·표현 위치를 구분하고 이전 점수를 새 기준으로 소급 변경하지 않습니다.
- 서버 전체 인덱싱 워커1개·질문 동시2건입니다. 초기 단일 서버에서 사용자별 동시1건·최근60초5건을 적용하며, 다중 인스턴스 전환 전 제한 저장소를 공유해야 합니다.

검색 로그에는 전략·키워드 후보 수·보존 그룹 수·벡터 보완 수·검색 시간을 기록합니다. 입력 로그에는 선택/실제 입력 그룹 수·출처 수·산출물 ID와 버전만 기록하고, 성공 응답 로그에는 답변 가능 여부·인용 수·단계별/전체 처리 시간을 기록합니다. 질문·원문·답변·키는 기록하지 않습니다. 동일 서버/기간의 `elapsedMs` 표본에서 p50/p95를 비교하며, 자동 인용 검증 통과를 답변 정확성으로 집계하지 않습니다. 답변 정확성은 별도 고정 자료 평가에서 각 주장이 실제 인용으로 뒷받침되는지, 가능·권장·의무·완료·부정의 범위를 강화하지 않는지 검토합니다. 추가 모델 검증 호출이나 금칙어 필터는 넣지 않습니다.

배포 시 기존 READY 자료는700자·겹침100자로 자동 재구성되지 않습니다. 제한된 팀에서 기존 버전·실행 ID 보호를 사용하는 내부 재준비를 완료한 뒤 자료 수·인용·질문 응답을 확인해야 합니다. 재준비에는 임베딩 비용이 발생하며 이번 구현에서 운영 재색인·배포는 수행하지 않습니다. 검색 전략 전환은 저장된 청크·벡터·원문 버전을 변경하지 않습니다.

기본 `RAG_ENABLED=false`에서는 유료 질문·인덱싱을 실행하지 않습니다. `OPENAI_API_KEY`에 Embeddings와 Chat Completions 쓰기 권한을 부여하고 `RAG_ENABLED=true`로 시작하면 기존 지원 자료와 신규 자료의 검색 준비를 진행합니다. 인덱싱 실패는 기존 원본 저장·조회에 영향을 주지 않습니다. 운영 배포와 활성화는 별도 작업입니다.

**V35 마이그레이션 전 준비:** PostgreSQL 서버에 해당 버전용 pgvector를 설치하고, 데이터베이스 관리 권한으로 아래 확장을 `public` 스키마에 준비합니다. 일반 애플리케이션 계정이 확장을 설치할 수 있다고 가정하지 않습니다. 비활성 설정도 DB 마이그레이션을 생략하지 않습니다.

```sql
CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA public;
```

검증은 PostgreSQL14.18·pgvector0.8.7에서 수행했습니다. 스키마는 Flyway가 관리하며 Spring AI 자동 스키마 생성은 사용하지 않습니다. Spring AI의 본문 포함 경고·상세 로그는 제한하고 자체 로그에는 단계·건수·실패 유형·사용량만 기록합니다.

일반 테스트는 외부 모델을 호출하지 않습니다. 별도 소규모 연결 검증은 `./gradlew verifySpringAi`, 명시적 유료 실호출은 `./gradlew verifySpringAiLive`이며 [검증 도구 안내](verification/spring-ai/README.md)를 따릅니다. 이 도구의 과거 연결 확인과 실제 서비스 API 계약 테스트를 구분합니다.

## 팀 홈 본인 작업 현황

`GET /api/teams/{teamId}/my-work-summary`는 현재 APPROVED 팀원에게 팀 전체 진행률과 본인의 담당·완료 비중, 담당분 완료율, 수행 지연 건수를 반환합니다. 로그인 세션으로 본인을 식별하며 GET에는 CSRF 헤더가 필요하지 않습니다. 리더도 본인 지표만 조회하고 MANAGER 역할만으로는 접근할 수 없습니다.

기존 작업·담당 배분에서 가중치를 작업당 한 번 합산하며 DONE만 완료로 집계합니다. 본인 수행 지연은 `dueAt < asOf`인 TODO/IN_PROGRESS/REVISING을 포함합니다. 팀 작업이 없으면 네 비율은 null이며, 팀 작업은 있지만 본인 담당이 없으면 담당·완료 비중은 0이고 담당분 완료율은 null입니다. 완료·가중치·배분이 바뀌면 현재 지표도 달라집니다.

팀 존재·승인 소속과 집계는 하나의 읽기 스냅샷에서 확인합니다. 집계 저장 테이블·내용 사본·쓰기/행 잠금과 조회에 따른 활동 갱신은 추가하지 않습니다. 1인 팀·팀빌딩 종료·구성 고정·팀 삭제 동결 중에도 현재 승인 팀원의 조회를 허용합니다. 응답 11필드와 오류·산식은 [팀 홈 API 명세](https://app.notion.com/p/3ef21f76795a81bb8a44c21cb86ddf16)를 따릅니다. 관리자 대시보드와 프론트 화면 연동은 별도 구현입니다.

## 관리자 대시보드

`GET /api/spaces/{spaceId}/manager-dashboard`는 해당 스페이스 MANAGER가 팀 구성·작업 진행·산출물·평가 제출 현황을 확인하는 조회 API입니다. 세션 인증을 사용하며 GET에는 CSRF 헤더가 필요하지 않습니다. 변경 권한을 추가하지 않으므로 팀 가입 결정·작업 수정·완료는 기존 팀 권한을 따릅니다.

`teamId`를 생략하면 팀별 요약을 ID 오름차순으로 반환하고 `members` 필드를 생략합니다. 같은 스페이스의 팀을 지정하면 해당 팀과 현재 APPROVED 전원의 수행 집계를 반환합니다. 팀 필터를 적용해도 전체 팀 수·미소속 USER 수는 유지합니다. 미소속 수에는 PENDING 신청자를 포함하고 MANAGER는 제외합니다. 대기 신청은 팀빌딩 종료 후 남은 PENDING도 포함합니다.

팀 진행률은 팀 홈과 같은 DONE 가중치/전체 가중치이며 작업이 없으면 null입니다. 팀·개인 지연은 TODO/IN_PROGRESS/REVISING에서 집계합니다. 상태별 수에는 revisingTaskCount를 제공하며 활동 정체는 IN_PROGRESS/REVISING의 마지막 활동이 48시간 이상 지난 경우입니다. `hasMinimumMembers`는 승인 인원2명 이상만 나타내며 동결·마감·개별 작업 권한을 대신하지 않습니다. 모든 집계는 하나의 읽기 스냅샷에서 계산하며 조회로 활동이나 회차 상태를 변경하지 않습니다.

평가 제출 집계는 PR #70의 고정 참여자와 최종 제출 시각을 사용합니다. 저장 상태가 OPEN이고 대시보드 asOf가 closesAt 이상이면 응답에는 CLOSED를 표시하며, DRAFT와 저장 상태·버전은 변경하지 않습니다. DRAFT는 세 제출 건수0·평가 예정, OPEN/CLOSED는 최종 제출한 사람 수를 계산하며 임시 응답·대상별 응답 수를 포함하지 않습니다. 평가 원문·평가자·개별 점수를 노출하지 않습니다. 각 팀의 `reportId`·`reportStatus`를 실제 리포트에 연결합니다. 미생성은 두 필드 모두 null, 생성된 리포트는 실제 ID와 UNPUBLISHED/PUBLISHED를 반환합니다. 전체·팀 선택 조회에 같은 계약을 적용하고 리포트 내용은 기존 상세 API에서 조회합니다. 관리자 팀원별 작업 상세는 전용 수행 조회 API에서 제공하며 프론트 화면·운영 배포는 별도입니다. 필드·오류·산식은 [관리자 대시보드 명세](https://app.notion.com/p/3e921f76795a811ea9cec865bcb53cb7)를 따릅니다.

`GET /api/teams/{teamId}/members/{userId}/contributions`는 같은 스페이스 MANAGER에게 현재 APPROVED 팀원의 담당 작업·본인 배분/수행 설명·작업 버전·연결 산출물 요약을 제공합니다. 담당 작업이 없으면 빈 배열이며 작업과 자료는 같은 DB 읽기 스냅샷에서 조회합니다. 다른 담당자의 설명·평가 원문·파일 내부 경로를 추가하지 않고 기존 팀 전용 작업 상세·수정·완료 권한을 유지합니다. 산출물 원본은 기존 조회·다운로드 API의 권한을 따릅니다. 상세 계약은 [관리자 팀원별 수행 작업 조회 명세](https://app.notion.com/p/3ef21f76795a81379b97cb4561af1187)를 따릅니다.

## 리소스 응답과 리포트 생성 계약

스페이스 생성·참여·상세 조회·기간 수정은 SpaceResponse를 반환합니다. 팀 생성·상세 조회는 TeamDetailResponse를 반환하며 목록은 요약 응답을 유지합니다.

평가 회차의 마감과 작업 집계 기준은 FINAL closesAt 하나를 사용합니다. 리포트는 해당 팀의 입력 확정 후 `POST /api/teams/{teamId}/report`로 한 번 생성하며 최초201, 반복 요청은 저장된 결과를200으로 반환합니다. 같은 경로의 GET으로 조회하고 스페이스 관리자가 `POST /api/reports/{reportId}/publish`로 공개합니다. 리포트 상태는 UNPUBLISHED/PUBLISHED이며 생성 결과는 불변입니다. 리포트 재계산·리포트 버전은 제공하지 않습니다. 평가 회차와 작업·산출물의 수정 버전 검사는 유지합니다.

생성 요청에는 선택적으로 `{"taskPercent":50,"midPercent":20,"finalPercent":30}`을 보낼 수 있습니다. 각 비율은0~100 정수이고 합계는100이어야 합니다. 본문 생략 시 확정된 스페이스 공통 비율을 사용하며, 아직 미확정이면70/10/20을 사용합니다. 첫 리포트 생성 성공과 같은 트랜잭션에서 공통 비율을 확정합니다. 이후 다른 팀도 같은 비율을 사용하며, 다른 비율을 요청하면409 `REPORT_WEIGHTS_LOCKED`입니다. 생성 실패 시 비율은 확정되지 않습니다. `SpaceResponse.reportWeights`는 미확정이면 null, 확정 이후에는 세 비율이며 `ReportResponse.weights`는 계산 당시 비율을 항상 제공합니다.

두 회차가 DB에 CLOSED로 저장되고 해당 팀의 고정 구성원 전원이 최종 제출해야 생성·공개할 수 있습니다. 다른 팀의 미제출은 차단 조건이 아닙니다. 마감 정리 전 저장 OPEN은 생성하지 않으며, 마감 직전 진행 중인 작업 변경이 끝난 뒤 입력을 읽습니다. 생성과 공개는 팀당 직렬화하고 같은 요청을 반복해도 ID·계산 결과·생성/공개 시각을 바꾸지 않습니다.

개인별 종합점수는 평균 완료 작업량 기준 작업 점수(상한100)와 MID/FINAL 수신 절대 평점의100점 환산값을 공통 비율로 가중 합산합니다. 각 대상은 네 항목×(N−1)개 유효 점수를 받아야 합니다. 팀원 점수 합계를100으로 보정하지 않으며, 원본 분수로 계산한 최종점수는 소수 첫째 자리 HALF_UP, 비율·평균·환산/반영점수는 소수 넷째 자리입니다. 팀 작업량0에서 작업 비중이 양수이면409 `REPORT_UNCALCULABLE`, 작업 비중0이면 `taskRatioPercent`·`taskScore`는 null이고 반영점수는0입니다. 두 회차 마감·전원 제출은 비중0%여도 필요합니다. 상세 산식은 [종합 평가 리포트 계약](https://app.notion.com/p/3e921f76795a81e3811cf8487cab086a)을 따릅니다.

MANAGER는 비공개/공개 리포트의 모든 고정 구성원 결과를 조회하고, 현재 APPROVED 일반 팀원은 공개 후 본인 결과1개만 `members`로 받습니다. `members[].totalScore`가 종합점수이고 `members[].details`가 본인의 계산 상세입니다. 타인의 이름·점수·상세·순위·팀 평균을 일반 팀원에게 반환하지 않습니다. 기존 전체 합계·최종 기여율·본인 별도 상세·반올림 보정 필드는 제거했습니다. API에 구버전 읽기 분기나 계산 버전 필드를 두지 않습니다. 프론트는 종합점수를 ‘점’으로 표시하고 현재 구조에 맞춰 연동해야 합니다. 대시보드의 기존 진행 현황·관리자 원문 권한은 유지합니다.

`GET /api/teams/{teamId}/report/evidence`도 고정 `evaluatedMemberCount`·`totalScore`·동일 계산 상세와 작업량 요약을 제공합니다. 일반 팀원의 다른 userId 지정은403이며 관리자는 대상을 선택할 수 있습니다. 점수·작업량·배분·완료일은 스냅샷이고 current 작업명·본인 수행 설명·자료 요약은 현재 정보입니다. 현재 자료가 없어도 확정 점수는 바뀌지 않습니다.

V42는 개발 리포트 전체·해당 공개 알림/대기 아웃박스를 삭제하고 스페이스의 확정 비율을 초기화합니다. 원본 작업·산출물·회차·평가 응답은 유지하며 새 산식으로 다시 생성·공개해야 합니다. 기존 Flyway 파일을 수정하지 않고 새 마이그레이션을 적용합니다. 프론트도 구버전 화면·모의 응답 분기 없이 새 DTO로 전환해야 하므로 백엔드 배포 전 함께 연동 상태를 확인합니다. 이번 구현은 운영 DB의 직접 정리나 배포를 수행하지 않습니다.

## 관리자 팀별 동료 평가 상세 조회

`GET /api/evaluation-rounds/{roundId}/teams/{teamId}/responses`는 해당 스페이스 MANAGER에게 마감된 MID/FINAL의 최종 제출 평가 원문을 제공합니다. 팀 전원 제출이나 리포트 생성·공개를 요구하지 않으며, 고정 참여자 기준 제출 의무·제출·미제출 인원과 평가자별 대상 응답을 구분합니다. 임시 저장은 제외하고 조회 시점의 이름·네 점수·사유·최종 제출 시각을 반환합니다.

DB에 저장된 CLOSED만 허용하고 DRAFT/OPEN은 `409 ROUND_NOT_CLOSED`로 응답합니다. 화면의 마감 표시만으로 조회하지 않으며 GET이 회차를 마감하거나 감사 기록·평가 원문 사본을 추가하지 않습니다. 일반 팀원에게는 원문을 제공하지 않고 대시보드·중간 피드백·리포트의 기존 공개 범위를 유지합니다. 필드·오류·정렬 계약은 [관리자 팀별 동료 평가 상세 명세](https://app.notion.com/p/3f921f76795a8175958bf3ff71a13fd7)를 따릅니다.

## 팀·평가 응답 계약

- 팀원 역할은 `role: LEADER / MEMBER` 하나로 표현합니다. 팀 상세의 leaderId와 일치합니다.
- 팀 삭제 요청 응답은 `id`, `teamId`, `status`, `version`, `requestedBy`, `requestedAt`, `canDelete`, `taskCount`, `deliverableCount`, `members`, `workFrozen`입니다. 동의 대상 수와 동의 수, 본인 동의 여부는 같은 응답의 `members[].decision`에서 계산합니다. `canDelete`는 호출자의 리더 권한과 구성 동결까지 서버가 판단합니다.
- 중간 피드백 목표 응답은 `roundId`, `teamId`, `asOf`, `members`입니다. 마감 후 불변인 피드백 조회에는 회차 버전을 제공하지 않습니다. 평가 회차 일정 수정의 version/expectedVersion은 유지합니다. 중간 피드백 백엔드 API는 main에 구현되어 있습니다.

## 평가 일정과 마감 표시

회차 일정 수정은 DRAFT와 OPEN 모두 MID 마감이 FINAL 시작보다 늦지 않도록 검사합니다. OPEN은 시작 시각을 유지하고 기존 마감 전에 미래의 마감으로만 조정할 수 있습니다. MID 마감과 FINAL 시작이 같으면 허용합니다. 충돌은 `409 EVALUATION_SCHEDULE_CONFLICT`이며 일정·버전·참여자·기존 평가·감사 기록을 변경하지 않습니다.

회차 목록은 요청 기준 시각을 한 번 정하고 저장 상태가 OPEN이며 `현재 시각 >= closesAt`이면 응답에 CLOSED를 표시합니다. DRAFT는 기한이 지나도 DRAFT를 유지합니다. 이 표시는 DB 상태·version·평가 데이터를 변경하지 않습니다. DB의 OPEN→CLOSED 전환은 기존30초 주기 마감 워커가 처리하고, 그 전에도 실제 마감 시각부터 제출·업무 변경을 차단합니다. 관리자 대시보드의 회차 표시도 같은 기준을 사용합니다.

## 개인 알림함과 통합 내 할 일

입력·응답·권한의 개발 기준은 [개인 알림·통합 내 할 일 계약](https://app.notion.com/p/4062567033ac814fbfc8c29f620e85ea)과 연결된 상세 API입니다. 작업·평가 통합 화면은 [통합 조회 명세](https://app.notion.com/p/4062567033ac812a9e06d56cd995025c)의 `/api/me/todos`를 사용합니다.

| API | 용도 |
| --- | --- |
| `GET /api/me/tasks?page=0&size=20` | 전체 스페이스의 본인 담당 미완료 작업 |
| `GET /api/me/todos?page=0&size=20` | 전체 스페이스의 본인 미완료 작업·미제출 MID/FINAL 동료평가 통합 조회 |
| `GET /api/me/notifications?filter=ALL&size=20` | 본인 알림함·커서 페이지 |
| `GET /api/me/notifications/unread-count` | 현재 접근 가능한 미읽음 수 |
| `PATCH /api/me/notifications/{id}/read` | 본인 알림 최초 읽음 |
| `POST /api/me/notifications/read-all` | 요청 스냅샷의 본인 미읽음 전체 읽음 |

모두 사용자 세션이 필요하고 읽음 변경에는 같은 세션의 CSRF 토큰이 필요합니다. 조회 대상은 세션 사용자로 고정합니다. 알림을 읽어도 작업 완료·평가 제출·가입 승인·팀 삭제 동의는 처리하지 않습니다.

작업 전용 `/api/me/tasks`는 현재 스페이스와 APPROVED 팀 소속, 본인 담당 배분이 모두 유효한 `TODO/IN_PROGRESS/REVISING`만 `dueAt ASC,taskId ASC`로 반환합니다. DONE은 제외합니다. 시작일 전·기한 경과·FINAL 마감·팀 삭제 동결·최소 인원 미달인 미완료 작업도 표시하고 `workRestrictionReasons`로 업무 제한을 안내합니다. 실제 완료·수정은 기존 작업 상세 API의 권한·버전·조건을 다시 검사합니다. 목록은 DTO 배열 자체이며 빈 결과는 `[]`입니다. 완료 탭·summary·상태/날짜별 필터는 제공하지 않습니다.

통합 화면은 `/api/me/todos` 응답의 `items`에서 `type`으로 작업과 동료평가를 구분하고 `(type,id)`를 항목 키로 사용합니다. `totalCount`는 페이지 크기와 관계없는 동일 조건의 전체 작업·미제출 평가 수입니다. 기존 배열 응답을 사용하는 프론트는 `response.items`와 `response.totalCount`로 변경해야 합니다. 빈 페이지에서도 `totalCount`는 실제 전체 수를 유지하며 목록과 같은 시점으로 계산합니다. 기존 `/api/me/tasks`는 작업 전용 호환 경로로 유지합니다. 평가는 최종 제출하거나 마감되면 목록에서 빠지며 임시 저장·알림 읽음은 완료로 처리하지 않습니다. 기존 평가 작성 화면으로 이동해 제출합니다. 이 조회 확장에 새 마이그레이션이나 필수 환경 변수는 없습니다.

알림 목록은 `{items,nextCursor}` 객체 자체를 반환합니다. `filter=ALL/UNREAD`, `accessibleOnly=true/false`, `size=1~100`을 지원하며 다음 페이지는 반환된 커서를 그대로 사용합니다. 헤더의 최근5개는 `filter=ALL&accessibleOnly=true&size=5`로 조회합니다. 접근 불가 기록은 전체 목록에 일반 안내/null로 가리고 안 읽음·헤더·카운트에서 제외합니다. 개별 읽음 반복은 최초 `readAt`을 유지하고, 모두 읽음 중 새로 커밋된 알림은 미읽음으로 남습니다.

업무 전이와 당시 수신자는 같은 DB 트랜잭션의 개인 알림 아웃박스에 저장합니다. 기본1초 주기의 전달 워커가 재시도하며 사건·수신자 유일성으로 중복을 방지합니다. 실패한 전달은30초 후 재시도합니다. 작업 배정·마감/배분 변경·담당 제외·완료/재수정·댓글 최초 작성·실제 평가 OPEN·최초 리포트 공개·팀 가입 승인/반려를 연결합니다. 자기 행동·동일 값 저장·댓글 수정에는 새 알림을 만들지 않습니다.

평가 마감 임박 워커는 기본30초마다 실제 OPEN·본인 미제출·남은 시간24시간 이내를 확인합니다. 마감 일정 변경마다 내부 식별자를 바꾸며 전달 직전에도 최신 일정·최종 제출·기한을 재검사합니다. 알림을 조회해서 회차가 개방/마감되거나 예약 알림이 생성되지는 않습니다. 과거 알림은 원본 데이터/권한을 복원하지 않으며 댓글·평가·산출물 원문을 복제하지 않습니다.

V40은 개인 알림·아웃박스·공유 커서 서명 키와 평가 회차의 리마인더 일정 식별자를 추가합니다. 서명 키는 DB에 한 번 생성해 인스턴스/재시작 사이에 공유하므로 신규 필수 환경 변수는 없습니다. 배포 시 기존 Flyway 파일을 수정하지 않고 V40 적용과 Hibernate 검증을 확인합니다. 아웃박스·커서 키는 DB 백업 범위에 포함합니다. Spring 설정 `app.notifications.delivery-delay`/`app.notifications.reminder-delay`로 워커 간격을 조정할 수 있습니다. 초기 알림 자동 만료·이메일·웹 푸시는 제공하지 않습니다.

관련 계약 검증은 별도 로컬 PostgreSQL 테스트 DB에서 실행합니다. 운영/개발 원본 DB를 지정하지 않습니다.

```powershell
./gradlew.bat test --tests com.fairplay.notification.PersonalWorkspaceIntegrationTest --tests com.fairplay.report.ReportIntegrationTest bootJar
```


## 평가 회차 자동 처리

평가 회차 일정을 저장하면 기본 30초 주기의 워커가 마감된 회차를 먼저 정리한 뒤 기간 안의 시작 대기 회차를 개방합니다. 정각 개방을 보장하지 않으며, 재시작 후에도 마감 전이면 다시 처리합니다. 지연 개방으로 기존 마감 시각이 연장되지는 않습니다.

회차별 트랜잭션으로 처리하므로 한 회차의 실패가 다른 회차의 시작·마감을 취소하지 않습니다. 업무 조건이 부족하면 대기 상태를 유지하고, 예상하지 못한 처리 오류는 서버 로그의 회차 ID로 확인합니다. 조회의 `startBlockReasons`는 현재 업무 조건이며 장애 로그를 반환하지 않습니다. 미시작 상태로 마감이 지났으면 일정을 재설정해야 합니다.

V41은 실제 개방 시각 `opened_at`을 추가합니다. 기존 회차의 알 수 없는 개방 시각은 null로 유지합니다. 신규 필수 환경 변수는 없으며 배포 시 V41 적용과 Hibernate 검증을 확인합니다. 자동 시작과 응답의 상세 계약은 노션 API 명세서를 따릅니다.

작업이 DONE 또는 REVISING으로 실제 전환되면 실행자를 제외한 현재 공동 담당자에게 TASK_COMPLETED 또는 TASK_REVISING 알림을 보냅니다. 공동 담당자 전원의 수행 설명 작성 후 담당자 한 명이 전체 작업을 완료하며, 전원 완료 동의 절차는 두지 않습니다. 알림은 전환과 같은 트랜잭션에서 접수하고 반복 전달은 중복 생성하지 않습니다. 재완료는 새 완료 사건이며 일반 진행 전환·같은 상태 저장·실패 요청은 새 상태 알림을 만들지 않습니다. 가중치·담당 배분 등 기존 수정 권한은 유지합니다.

## 공지사항 전체 개수·문서 첨부

개발 기준은 [공지사항 도메인 계약](https://app.notion.com/p/4092567033ac81e9b645c359e2dd2078)과 연결된 API 상세입니다. `GET /api/spaces/{spaceId}/announcements`는 `{items,totalCount}`를 반환하므로 기존 배열 파싱을 `response.items`로 변경하고 전체 개수는 `response.totalCount`를 사용해야 합니다. 공지 응답에는 `attachments` 배열이 포함됩니다.

기존 JSON API로 공지를 생성한 뒤 `/api/spaces/{spaceId}/announcements/{announcementId}/attachments`에 `metadata` JSON(`expectedVersion`)과 `file` 한 개를 multipart로 업로드합니다. 관리자는 파일을 추가·삭제하고 스페이스 회원은 `/{attachmentId}/file`에서 다운로드합니다. 첨부 변경도 공지 버전을 증가시키므로 응답의 최신 버전을 다음 수정·삭제에 사용하세요.

문서 형식·파일 크기 검사는 산출물과 같고 공지당 최대10개입니다. 기존 `app.deliverables.storage-root` 비공개 원본 디렉터리와 파일 정리 워커를 공유하며, 새 필수 환경 변수는 없습니다. 공지 첨부는 팀 산출물·팀 원본 용량·AI/RAG 입력에 포함되지 않습니다.

V43은 첨부 테이블과 삭제 시 파일 정리 큐를 등록하는 트리거를 추가합니다. 배포 시 V43 적용·Hibernate validate와 기존 DB/원본 백업을 확인하세요. 첨부·공지·부모 스페이스의 참조 제거가 커밋된 뒤 원본을 정리하며, 재시도 큐는 DB 백업 범위에 포함됩니다. 공유 워커는 산출물과 공지 첨부의 현재 참조를 모두 보호합니다.

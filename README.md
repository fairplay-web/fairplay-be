# Fairplay Backend

Fairplay 서비스의 Spring Boot 백엔드 프로젝트입니다.

## 기술 구성

- Java 17
- Spring Boot 3.5.16
- Gradle
- Spring Web
- Bean Validation
- Spring Security + Spring Session JDBC
- Spring Data JPA + PostgreSQL
- Flyway

## 실행 방법

PostgreSQL에 애플리케이션 전용 DB와 사용자를 생성한 후 `.env.example`을 참고해 환경변수를 설정합니다.
애플리케이션은 실행 디렉터리의 `.env`를 properties 형식으로 읽습니다.
IDE의 작업 디렉터리를 `fairplay-be`로 설정하고, `.env`에는 따옴표나 `export` 없이 `KEY=value` 형식으로 입력하세요.
IDE 또는 운영체제의 환경 변수가 있으면 `.env`보다 우선합니다. 설정 변경 후에는 백엔드를 재시작하세요.

```bash
./gradlew bootRun
```

기본 서버 주소는 `http://localhost:8080`입니다. 포트를 변경하려면
`SERVER_PORT` 환경 변수를 설정하세요.

## 테스트

Java 17과 별도 로컬 PostgreSQL 테스트 DB가 필요합니다. 테스트는 Docker를 사용하지 않습니다.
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

`UserJourneyIntegrationTest`는 임의 포트의 실제 HTTP 서버에서 로그인으로 발급된 세션 쿠키와 CSRF 토큰을 사용합니다. 스페이스 생성·초대·팀 신청과 승인, 작업·개인 수행 설명·TEXT/FILE 산출물, 선택 AI 검토, 반려·보완·승인, MID/FINAL 제출과 마감, 관리자 조회·리포트 생성·공개를 순서대로 검증합니다. 별도 시나리오는 후임 리더 지정 탈퇴와 전원 동의 팀 삭제·파일 교체/정리를 확인합니다.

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
- 요청 시각은 `2026-10-03T09:00:00+09:00` 또는 `2026-10-03T00:00:00Z`처럼 오프셋을 포함해야 합니다.
  오프셋 없는 시각과 숫자 타임스탬프는 거절합니다. 응답은 UTC의 `Z` 표기이고 nullable 필드는 JSON null을 유지합니다.
- JPA 시각은 UTC로 정규화하고 PostgreSQL 연결의 시간대를 UTC로 설정합니다. V7은 기존 스페이스·팀·작업의
  11개 timestamp 열을 **Asia/Seoul의 기존 시각**으로 해석해 timestamptz로 변환합니다. 이미 timestamptz인 사용자 시각과
  epoch 기반 세션 시각은 변경하지 않습니다. 배포 전 기존 데이터의 시간대가 이 전제와 일치하는지 확인해야 합니다.
- 허용 Origin에서 GET·POST·PATCH·PUT·DELETE·OPTIONS를 사용할 수 있습니다. PUT·DELETE도 동일한 세션·CSRF 규칙을 적용합니다.
- 작업 PATCH에서 생략한 필드는 유지하고, 입력한 제목·설명은 빈 문자열을 허용하지 않습니다.
  담당자 교체는 유지자의 수행 설명을 보존하고 신규 담당자는 초기화하며 제외자는 제거합니다. 하나의 트랜잭션으로 처리합니다.

스페이스·팀의 후속 계약은 아래 2단계에 구현했습니다. 작업 계약은 아래 3단계에 구현했습니다.
산출물은 4단계, 완료 승인 이력과 개인 수행 설명은 5단계에 구현했습니다. 평가 회차의 첫 MID 구성 동결 연동은 후속 단계입니다.
PUT·DELETE의 CORS 허용이 해당 업무 API 구현을 의미하지는 않습니다.

통합 테스트는 각 테스트 전후에 테스트 DB의 스페이스·팀·작업·사용자·세션 데이터를 정리합니다.
V6→V7 이전 테스트는 별도 스키마에서 UTC와 America/New_York 연결을 사용해 값과 null 보존을 확인합니다.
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
  생성·신청·승인은 같은 스페이스 행 잠금 뒤 현재 시각과 승인 소속을 검사합니다.
- 종료 후 PENDING을 보존하고 거절을 허용합니다. 기간 연장 후 기존 PENDING을 승인할 수 있습니다.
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
- 감사 로그는 기간 변경·팀 신청 결정·부리더 지정의 변경 필드와 식별자만 저장합니다. 기록 실패 시 업무 변경도 롤백합니다.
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
완료 요청 전 승인자 적격성 재검증과 기존 PENDING의 reviewerId·선정 유형 고정은 아래 완료 승인 계약을 따릅니다.
외부 ERD 변경·운영 DB 이전·EC2 배포는 이번 작업에 포함하지 않습니다.

### 검증

Docker 없이 별도 로컬 PostgreSQL에서 전체 테스트와 bootJar를 실행합니다.
SpaceTeamBuildingIntegrationTest는 고정 시각의 기간 경계·권한·재신청·감사 롤백·동시 발급/가입/승인을 검증합니다.
SpaceTeamHttpIntegrationTest는 실제 HTTP 서버에서 쿠키·CSRF·PostgreSQL 세션을 이용한
스페이스 생성·참여 → 팀 신청·승인·부리더 지정 → 신규 조회·기간 변경 → 코드 철회·로그아웃 흐름을 확인합니다.
Google 응답은 테스트에서 대체하며 실제 계정 로그인과 운영 배포 성공을 의미하지 않습니다.


## 작업 계약 — 3단계

작업의 `startAt`은 계획 시작 시각입니다. 생성 시 마감 시각 `dueAt`과 함께 입력하고 `startAt <= dueAt`을 지킵니다. 시작 전 수행이나 과거 일정 등록을 제한하지 않으며 실제 착수 시각을 기록하지 않습니다. 수정 시 생략하면 유지하고 명시적 null은 거절합니다. 모든 작업에 시작일이 존재하며, 기존 미설정 작업은 V30에서 생성일과 마감일 중 더 이른 시각으로 채웁니다. 작업 목록·상세·변경 응답과 관리자 팀원별 수행 조회에서 확인할 수 있습니다. 시작일은 AI 검토 입력·기여도 산식·마감 지연 집계에 포함하지 않습니다.

기존 생성·보드·수정 응답에 `lastActivityAt`, `completionReviewerId`,
`completionBlockReason`으로 완료 요청 가능 여부를 제공합니다. null이면 요청 가능하며, 값이 있으면 해당 사유로 차단합니다.
작업 생성은 리더를 포함한 APPROVED 팀원이 2명 이상일 때만 허용합니다. PENDING/REJECTED 인원은 제외하며,
2명 미만이면 409 `INSUFFICIENT_TEAM_MEMBERS`를 반환하고 작업·배분을 저장하지 않습니다.
팀 상세의 `canCreateTask`도 호출자가 APPROVED이고 승인 팀원이 2명 이상일 때만 true입니다.
작업 생성은 팀빌딩 기간과 무관하며, 담당자는 1명이어도 되고 전원 담당 배분도 허용합니다.
보드는 createdAt DESC, id DESC로 안정 정렬하며 담당자 목록을 일괄 조회합니다.
스페이스 MANAGER 역할만으로 팀 작업에 접근할 수 없습니다.

| 경로 | 권한·응답 |
| --- | --- |
| `GET /api/tasks/{taskId}` | 해당 팀 APPROVED, 200 TaskDetailResponse |
| `PATCH /api/tasks/{taskId}` | 상세·배분: 리더/부리더 또는 현재 담당자, 상태: 현재 담당자, 200 TaskResponse |
| `DELETE /api/tasks/{taskId}?expectedVersion=0` | 리더/부리더, 204 |
| `PATCH /api/tasks/{taskId}/completion-reviewer` | 리더/부리더 또는 현재 담당자, 200 `{taskId,reviewerId,version}` |

### 수정·잠금·활동

- 수정과 승인자 변경의 JSON에는 `expectedVersion`(필수, 0 이상)이 필요합니다.
  삭제에는 같은 값을 **쿼리**로 보냅니다. 오래된 값은 409 `VERSION_CONFLICT`입니다.
- 승인된 현재 담당자는 제목·설명·가중치·마감일·담당자·배분율을 모두 수정할 수 있습니다.
  리더/부리더는 비담당자여도 상세·배분을 수정할 수 있지만 상태 변경은 현재 담당자만 가능합니다.
- 변경 전 담당 배분으로 상세·상태 변경 권한을 검사합니다. 상세·상태를 섞은 요청은 두 권한을 모두 충족해야 합니다.
  리더가 요청 본문에서 자신을 새 담당자로 넣는 방식으로 상태 변경 권한을 얻을 수 없습니다.
  일반 담당자가 자신을 배분에서 제외하면 저장 후 상세·배분·상태 수정 권한을 잃습니다.
  클라이언트는 저장 전 이 권한 상실을 안내하고, 성공 후 담당 배분과 팀 역할로 편집 화면을 갱신해야 합니다.
- TODO/IN_PROGRESS만 수정·삭제·승인자 변경을 할 수 있습니다. PENDING_APPROVAL/DONE은 409 `TASK_LOCKED`이며,
  일반 PATCH에서 두 상태를 직접 요청하면 400 `INVALID_TASK_STATUS`입니다.
- 생략한 필드는 유지합니다. 보낸 title/description/weight/dueAt/status/assignees/completionReviewerId의 명시적 null은 400입니다.
  expectedVersion 외 수정 필드가 없으면 400 `TASK_UPDATE_REQUIRED`입니다.
- 버전 확인·배분 교체·감사 기록을 한 트랜잭션에서 처리합니다. 같은 값 수정도 version과 updatedAt은 증가/갱신하지만,
  **lastActivityAt은 실제 내용·상태·배분·승인자 변경에만 갱신**합니다. 조회·배분 순서만 변경·동일 승인자 재지정은 활동으로 세지 않습니다.
- 작업 생성은 스페이스·팀 행을 잠그지 않습니다. 수정·삭제·승인자 변경은 해당 작업 행만 잠그고,
  잠금 획득 후 팀 역할·승인 소속·기존 담당 배분을 읽어 검증합니다. 같은 스페이스의 다른 작업은 함께 잠그지 않습니다.
- 작업 권한과 승인자 적격성은 검증 시점 기준입니다. 검증 직후 부리더가 변경되거나 팀원이 승인되더라도
  이미 검증을 통과한 요청은 완료될 수 있습니다. 실제 완료 요청은 Task 잠금 뒤 현재 승인자 적격성과 자기 요청 여부를 다시 검사합니다.
- 부리더 변경은 해당 팀 행만 잠가 동시 변경과 변경 전후 감사 기록을 보호합니다.
  팀빌딩 기간 변경·팀 생성·가입 신청/승인/거절·참여 코드 발급/재발급/철회/가입의 스페이스 잠금은 유지합니다.
- 작업 수정/승인자 변경은 변경한 필드와 식별자를 activity_logs에 기록합니다. 저장 실패 시 작업·배분·버전도 롤백합니다.

수정 예시:

```json
{"expectedVersion":0,"title":"회원 탈퇴 정책 반영"}
```

### 승인자 필수 선택·전원 담당 예외

생성 요청의 `completionReviewerId`(UUID)는 필수입니다. 비담당 리더 → 비담당 부리더 → 비담당 팀원은
화면의 추천 순서이며 적격 후보 중 자유롭게 선택할 수 있습니다. 선택한 승인자를 저장하고 자동 재배정하지 않습니다.
팀원 목록은 `userId`, `name`, `role(LEADER/DEPUTY/MEMBER)`을 제공합니다. 프론트는 역할과 작성 중 담당 배분으로 승인자 후보를 구성합니다.

- 승인된 비담당 팀원이 있으면 승인된 비담당자만 선택할 수 있습니다.
- 모든 APPROVED 팀원이 담당자인 경우에만 담당 리더/부리더도 선택할 수 있습니다. 일반 담당 팀원은 이 예외에 해당하지 않습니다.
- 리더/부리더 또는 변경 전 현재 담당자는 일반 PATCH의 `completionReviewerId`나 별도 승인자 변경 API로 변경합니다.
  배분 변경으로 기존 승인자가 부적격해지면 같은 PATCH에 적격 승인자를 함께 보내야 합니다.
  그렇지 않으면 400 `INVALID_REVIEWER`로 전체 변경을 거절하고 작업·배분·버전·감사 기록을 보존합니다.
- 완료 가능 안내는 담당자 여부 → IN_PROGRESS 여부 → 선택된 승인자 적격성 → 요청자와 승인자 불일치 → 최소 승인 인원 → 공동 수행 설명을 검사합니다.
  차단 이유는 `NOT_ASSIGNEE`, `INVALID_TASK_STATE`, `REVIEWER_UNAVAILABLE`, `REVIEWER_IS_REQUESTER`,
  `INSUFFICIENT_TEAM_MEMBERS`, `CONTRIBUTION_DESCRIPTION_REQUIRED`, `DELIVERABLE_REQUIRED`이며 가능하면 null입니다.
  완료 요청에는 해당 작업에 연결된 산출물 최소 1개가 필요합니다. 생성 시에는 자료가 필요하지 않습니다.
  모델의 지원 형식·입력 한도와 검토 실행 여부는 완료 요청 조건으로 사용하지 않습니다.
  전원 담당에서도 선택된 승인자 본인은 완료 요청을 할 수 없으며 다른 담당자가 요청해야 합니다.
- 팀원 추가 승인이나 부리더 교체로 선택된 승인자가 부적격해지면 안내를 차단합니다. 다음 수정 때 적격 승인자를 선택해야 합니다.
  실제 완료 요청에서도 현재 적격성과 요청자/승인자 분리를 검사합니다. PENDING에서는 요청 당시 승인자·선정 유형을 고정합니다.

생성 예시:

```json
{"title":"작업","description":"설명","weight":1,"dueAt":"2026-10-10T00:00:00Z",
 "assignees":[{"userId":"11111111-1111-4111-8111-111111111111","allocationPercent":100}],
 "completionReviewerId":"22222222-2222-4222-8222-222222222222"}
```

### 데이터 이전·후속 도메인

V9은 last_activity_at(TIMESTAMPTZ NOT NULL)과 nullable completion_reviewer_id(users FK)를 추가하고,
기존 작업의 last_activity_at을 기존 updated_at으로 보정합니다. 작업·배분·기존 version은 보존합니다.
V16부터 completion_reviewer_id는 NOT NULL이며 승인자 미지정 작업을 저장하지 않습니다.
기존 데이터 보완이나 미지정 작업을 위한 별도 호환 경로는 제공하지 않습니다.

작업 상세는 `{task,deliverableSummary,approvalStatus,contributions}`입니다.
연결 산출물과 최신 완료 요청 상태, 현재 담당자의 수행 설명을 실제 조회합니다. 이력 없는 작업의 approvalStatus는 null입니다.
실제 완료 요청·승인·반려 API는 아래 5단계에서 제공합니다.

삭제는 현재 작업과 담당 배분을 완전삭제하며 별도 삭제 이력을 만들지 않습니다.
연결 산출물·원본 파일 정리는 4단계에 연결했고 완료 요청 이력이 있으면 5단계의 `TASK_HISTORY_EXISTS`로 개별 삭제를 차단합니다.
리포트 연동은 해당 도메인 구현 단계에서 연결합니다.
기존 수정 감사 기록은 보존하며 삭제 행위를 위한 추가 이력은 기록하지 않습니다.
외부 ERD·운영 DB·EC2 배포는 변경하지 않았습니다.

### 검증

TaskContractIntegrationTest는 역할별 권한·null/생략·버전 충돌·상태 잠금·동시 수정/삭제·감사 롤백·활동 시각·승인자 적격성과
스페이스/팀 잠금과 독립적인 작업 처리·작업별 잠금·잠금 대기 후 최신 역할 확인·권한 검증 시점 기준 처리를 검증합니다.
SpaceTeamBuildingIntegrationTest는 부리더 변경의 스페이스 잠금 독립성과 동시 변경의 감사 기록 연결도 검증합니다.
TaskHttpIntegrationTest는 실제 HTTP 서버에서 쿠키·CSRF와 PostgreSQL 세션으로 가입 → 작업 생성 →
담당자 상태 변경 → 권한 오류/버전 충돌 → 상세/보드 → 완전삭제 → 로그아웃을 확인합니다.
Google 응답은 테스트에서 대체합니다. 실제 Google 계정 로그인·운영 서버 실행 검증과는 구분합니다.

## 산출물 파일 저장

상세 API·권한·운영 계약은 [산출물 도메인 계약](https://app.notion.com/p/3e921f76795a810a8c7adcde4213e4d6)에 정리합니다.
파일은 공개 정적 경로 밖에 저장하며 인증 다운로드 API로만 제공합니다. 운영에서는 `DELIVERABLE_STORAGE_ROOT`를 애플리케이션 실행 계정이 읽고 쓸 수 있는 전용 EBS 디렉터리로 설정합니다.

파일당 10 MiB·요청 12 MiB·팀 현재 원본 합계 1 GiB를 검사합니다. 신규 자료는 TEXT와 TXT/MD/PDF/DOC/DOCX/PPT/PPTX/XLS/XLSX 파일입니다. HWP/HWPX는 신규 업로드와 교체에서 400 `INVALID_DELIVERABLE_FILE`로 거절합니다.
V21에서 HWP/HWPX를 제외하고 V22에서 DOC/DOCX를 추가해 DB 파일 형식 제약도 현재 목록과 일치시킵니다. 기존 HWP/HWPX 레코드가 있는 DB는 배포 전 자료 삭제 또는 DB 초기화가 필요하며, 마이그레이션이 자료를 자동 삭제·변환하지 않습니다.
산출물 유형은 TEXT와 FILE만 지원합니다. TEXT 요청·응답 필드는 `text`이며 이전 `textOrUrl` 필드, URL 유형과 이미지 파일은 지원하지 않습니다. V16에서 본문 열을 `text`로 변경하고 현재 유형·파일 형식 제약을 적용합니다.
준비 파일은 저장 전에 `file_cleanup_jobs`에 1시간 예약하고 DB 참조가 확정되면 예약을 제거합니다. 미확정 파일과 교체·삭제 원본은 시작 5초 후부터 1분 주기로 최대 100개씩 정리하며 실패는 1분 뒤 재시도합니다. 성공한 작업 기록은 제거합니다.
DB와 파일의 일별 백업·7일 보관 및 실제 EC2 배포는 후속 운영 단계입니다. 승인 파일 사본은 생성하지 않습니다.
파일명·확장자·기본 시그니처·UTF-8(TXT/MD)·크기를 검사하고 MIME은 서버가 결정합니다. 파일 해시는 계산·저장·반환하지 않습니다. PDF/오피스 문서의 내부 내용은 파싱·추출·변환·렌더링하지 않습니다.
파일 교체는 내용 동일 여부를 비교하지 않고 작업 활동으로 기록합니다. 원본 저장 지원과 AI 검토 지원은 별개입니다. PDFBox 의존성은 없습니다.

## 완료 승인·개인 수행 설명 계약 — 5단계

| API | 호출자·동작 |
| --- | --- |
| `POST /api/tasks/{taskId}/completion-requests` | 현재 APPROVED 담당자. `expectedVersion`만 받고 201 완료 요청 생성 |
| `POST /api/approvals/{approvalId}/approve` | 요청에 고정한 승인자. 본문 없이 승인하고 200 반환 |
| `POST /api/approvals/{approvalId}/reject` | 고정 승인자. `reason`을 앞뒤 공백 제거 후 10~500자로 받고 200 반환 |
| `GET /api/teams/{teamId}/approvals?status=PENDING` | 현재 APPROVED 호출자에게 자신이 검토할 요청만 반환 |
| `GET /api/tasks/{taskId}/approvals` | 현재 APPROVED 팀원에게 기본 이력 배열 반환 |
| `PATCH /api/tasks/{taskId}/contribution` | 현재 APPROVED 담당자 본인의 수행 설명 저장·수정·비움 |

### 요청·결정·이력

- 완료 요청은 IN_PROGRESS에서 Task 행 잠금·현재 버전·승인 소속·담당 배분·최소 2명·선택 승인자 적격성을 검사합니다.
  해당 작업에 연결된 산출물이 없으면 409 `DELIVERABLE_REQUIRED`로 거절하고 작업·요청은 변경하지 않습니다.
  별도 `message`나 `reviewerId`를 받지 않습니다. 검토자는 기존 작업 설명·개인 수행 설명·최신 연결 산출물을 확인합니다.
- 비담당 승인자를 자유롭게 선택하고, 전원 담당이면 리더/부리더만 예외 후보로 허용합니다.
  요청자와 승인자는 달라야 합니다. 요청에 NON_ASSIGNEE/ALL_ASSIGNED_LEADER/ALL_ASSIGNED_DEPUTY·reviewerId·요청 전 Task version을 고정합니다.
  이후 부리더 교체만으로 대기 요청의 승인자를 바꾸지 않습니다. 결정 시에도 같은 팀 APPROVED·고정 reviewerId를 검사합니다.
- 완료 요청으로 작업 PENDING_APPROVAL·승인 요청 PENDING을 함께 생성합니다. 작업당 PENDING은 하나입니다.
  승인으로 DONE·APPROVED·감사 기록을 함께 저장하며, 반려로 IN_PROGRESS·REJECTED·반려 사유를 함께 저장합니다.
  어느 필수 저장이 실패해도 해당 요청 전체를 롤백합니다. 완료 승인에서 외부 AI 호출을 예약하지 않습니다.
- 같은 최종 결정을 반복하면 기존 결과를 반환하고 버전·감사를 다시 만들지 않습니다. 반대 결정은 409 APPROVAL_ALREADY_DECIDED입니다.
  이미 반려된 요청의 반복 응답은 원래 반려 결과이며, 이후 다른 완료 요청의 상태를 되돌리지 않습니다.
- 목록·이력은 id/taskId/status/requesterId/reviewerId/reason/requestedAt/decidedAt의 8개 기본 필드 배열입니다.
  reason은 REJECTED에서만 존재하고 그 외 null입니다. requestedAt DESC·id DESC로 정렬합니다.
- 승인 내용·배분·수행 설명·파일 사본은 저장하지 않습니다. PENDING_APPROVAL/DONE에서는 작업과 연결 산출물의
  등록·수정·교체·제거 및 개인 수행 설명 변경을 차단합니다. 팀 공용 미연결 자료는 자동 검토 대상이 아닙니다.
- 반려 후 현재 자료를 수정·교체·제거해도 기본 이력과 사유는 유지합니다. 과거 요청 당시 내용으로 최신 자료를 표시하지 않습니다.
  완료 요청 이력이 있는 작업의 개별 삭제는 409 TASK_HISTORY_EXISTS입니다. 팀 전원 동의 전체 삭제는 별도 후속 도메인입니다.

### 개인 수행 설명·조회 안내

- 요청은 `expectedVersion`과 필수 `contributionDescription`을 받습니다. null은 비움, 문자열은 앞뒤 공백 제거 후 10~1,000자이며 생략·공백 문자열은 400입니다.
  TODO/IN_PROGRESS의 현재 담당자 본인만 작성합니다. 리더·부리더·MANAGER가 다른 담당자의 설명을 대신 작성하지 않습니다.
- 저장 성공은 Task version·updatedAt을 갱신합니다. 실제 설명 변경에만 contributionUpdatedAt·lastActivityAt을 갱신하며 같은 값은 유지합니다.
  비우면 설명·설명 변경 시각은 모두 null입니다. 감사 기록에는 필드명·대상 ID·행위자만 저장합니다.
- 담당 배분 수정 시 유지자의 설명·변경 시각을 보존하고 신규 담당자는 null, 제외 담당자는 제거합니다.
  공동 담당자 2명 이상이면 전원의 설명이 있어야 완료 요청할 수 있으며 단독 담당 작업에서는 선택 사항입니다.
- 작업 상세의 contributions는 현재 담당자별 userId ASC 배열이고, approvalStatus는 실제 최신 완료 요청 상태입니다.
  완료 가능 안내도 공동 설명 누락을 반영하며 실제 요청에서 모든 조건을 다시 검사합니다.

### 마이그레이션·검증

기존에 적용한 Flyway 마이그레이션은 변경하지 않습니다.

ApprovalIntegrationTest와 ApprovalHttpIntegrationTest는 산출물 제출·완료 요청·결정·이력·권한·반려 사유·중복 처리·원자성을 검증합니다.

## 선택 AI 검토

담당자가 완료 요청 전에 AI 검토를 선택적으로 실행하고, 전체 요약·잘된 점·보완 제안·확인 한계를 참고해 산출물을 보완하는 흐름입니다.
담당자는 피드백과 근거를 확인하고 자료를 보완합니다. 지정 승인자가 최종 완료 여부를 판단합니다.

설명에 명시된 요구의 충족 여부와 산출물 자체의 오류·모순을 구분해 검토합니다. 요구 판단을 막는 모호함이나 제목·설명의 충돌은 핵심 `QUESTION` 1~2개와 `limitations` 및 요약의 판단 범위 안내로 제공합니다. 이미 기준이 명확하면 불필요한 질문을 만들지 않습니다. 질문에 대한 답변은 별도 API로 제출하지 않고 필요할 때 작업 설명을 수정한 뒤 기존 검토 POST로 다시 요청합니다. 설명의 실제 변경은 기존 결과를 `isCurrent=false`로 표시합니다. [합성 검증 사례와 확인 기준](evals/ai-review/README.md)은 일반 테스트와 분리해 수동 실호출에 사용합니다.

[AI 검토 도메인 계약](https://app.notion.com/p/3e921f76795a81b9b4eff5aa18ac4867),
[실행 API](https://app.notion.com/p/3f821f76795a8126ba70f02813a682dd),
[조회 API](https://app.notion.com/p/3f821f76795a81308efdd2da76c43d49)가 개발 기준입니다.

- `POST /api/tasks/{taskId}/ai-review`: 세션·CSRF 헤더와 작업 ID만 전송합니다. 현재 승인된 담당자가 TODO/IN_PROGRESS에서 실행합니다. 새 접수는 202, 현재 처리 중이거나 완료된 결과의 재사용은 200입니다.
- `GET /api/tasks/{taskId}/ai-review`: 현재 승인된 담당자 또는 지정 승인자가 조회합니다. PENDING/PROCESSING에서만 폴링하고 COMPLETED/FAILED에서는 멈춥니다. 미실행은 404 `AI_REVIEW_NOT_FOUND`입니다.
- 작업마다 현재 결과 한 건을 공유합니다. 제목·설명, 연결 산출물 추가·삭제, TEXT 본문 변경·파일 교체는 같은 트랜잭션에서 `isCurrent=false`로 표시합니다. 메타데이터·가중치·배분·개인 수행 설명 변경은 검토 입력을 바꾸지 않습니다.
- 실패하거나 입력이 달라진 검토는 같은 POST로 새로 실행합니다. 자동 재시도는 없으며 새 접수 간격은 공동 담당자 전체가 공유합니다. AI 실행 중에도 자료 수정·완료 요청·승인이 가능합니다.
- V26의 `task_ai_reviews`에서 대기 건을 가져와 한 번에 한 건 처리합니다. 외부 호출 중에는 작업 행 잠금을 유지하지 않습니다. 시간 초과·재시작으로 실패한 실행이나 교체된 실행의 늦은 응답은 저장하지 않습니다.
- 현재 워커는 **백엔드 인스턴스 하나**를 기준으로 합니다. 서버 재시작 시 PROCESSING은 REVIEW_INTERRUPTED, 제한 시간을 넘긴 실행은 REVIEW_TIMEOUT으로 종료하고 다시 호출하지 않습니다. 아직 시작하지 않은 PENDING은 전체 제한 시간 안에서 처리합니다.
- 작업 제목·설명과 모든 연결 산출물을 OpenAI Responses API에 전달합니다. TEXT는 본문, 파일은 원본 바이트이며 서버에서 파싱·변환하지 않습니다. TEXT 인용은 원문과 대조하고 파일 인용·위치는 모델의 안내로 제공합니다.

**기본값은 비활성화이며 실모델 검증은 별도입니다.** 테스트는 로컬 대체 서버로 요청·응답·실패 계약을 확인하며 OpenAI 비용이 발생하지 않습니다.
활성화하려면 키를 설정하고 새 피드백을 실모델로 검증한 뒤 `AI_REVIEW_ENABLED=true`로 재시작하세요. 파일은 TXT/MD/PDF/DOC/DOCX/PPT/PPTX/XLS/XLSX 중 **원본 검증을 마친 형식만** `AI_REVIEW_SUPPORTED_EXTENSIONS`에 등록합니다. 빈 목록에서는 TEXT 본문만 허용합니다.

원본을 전송해도 모델이 파일의 모든 내용을 읽는 것은 아닙니다. [OpenAI 파일 입력 안내](https://developers.openai.com/api/docs/guides/file-inputs)에 따르면 PDF는 텍스트와 페이지 이미지, 다른 문서는 추출 텍스트를 사용하며 PDF 외 문서의 내장 이미지·차트는 포함되지 않습니다. 스프레드시트는 시트마다 처음 최대 1,000행과 요약을 사용합니다. 이미지 중심 Office 자료나 큰 시트 전체 확인이 필요한 작업은 이 경로의 지원 범위를 벗어날 수 있습니다. 서버가 추출 누락을 검사하거나 문서를 변환하지 않으므로, 모델의 판독 실패 판단이 모든 누락을 탐지한다고 보장하지 않습니다.

FINAL `closesAt` 정각부터 AI 검토 POST는 기존 결과 재사용·수동 재실행을 포함해 `409 TASK_WORK_CLOSED`로 차단합니다. 회차의 DB 상태가 아직 OPEN이어도 실제 시각으로 검사하며, MID 마감과 스페이스 종료일은 기준으로 사용하지 않습니다. 마감 전 FINAL 일정을 수정하면 변경된 `closesAt`을 따릅니다.

접수·모델 호출 전 모두 같은 마감 조건을 확인합니다. 마감 전에 접수했지만 아직 호출하지 않은 검토는 `FAILED / REVIEW_NOT_EXECUTABLE`로 종료합니다. 이미 모델 호출을 시작한 검토는 기존 시간 제한·결과 검증 안에서 저장하며, 마감 후에도 기존 권한으로 GET 조회할 수 있습니다. FINAL 회차가 없으면 기존 작업 상태·팀 구성·팀 삭제 동결 조건만 적용합니다.

## 팀 홈 본인 작업 현황

`GET /api/teams/{teamId}/my-work-summary`는 현재 APPROVED 팀원에게 팀 전체 진행률과 본인의 담당·완료 비중, 담당분 완료율, 승인 대기·수행 지연 건수를 반환합니다. 로그인 세션으로 본인을 식별하며 GET에는 CSRF 헤더가 필요하지 않습니다. 리더·부리더도 본인 지표만 조회하고 MANAGER 역할만으로는 접근할 수 없습니다.

기존 작업·담당 배분에서 가중치를 작업당 한 번 합산하며 DONE만 완료로 집계합니다. 본인 수행 지연은 `dueAt < asOf`인 TODO/IN_PROGRESS만 포함하고 승인 대기는 별도로 표시합니다. 팀 작업이 없으면 네 비율은 null이며, 팀 작업은 있지만 본인 담당이 없으면 담당·완료 비중은 0이고 담당분 완료율은 null입니다. 승인·가중치·배분이 바뀌면 현재 지표도 달라집니다.

팀 존재·승인 소속과 집계는 하나의 읽기 스냅샷에서 확인합니다. 집계 저장 테이블·내용 사본·쓰기/행 잠금과 조회에 따른 활동 갱신은 추가하지 않습니다. 1인 팀·팀빌딩 종료·구성 고정·팀 삭제 동결 중에도 현재 승인 팀원의 조회를 허용합니다. 응답 12필드와 오류·산식은 [팀 홈 API 명세](https://app.notion.com/p/3ef21f76795a81bb8a44c21cb86ddf16)를 따릅니다. 관리자 대시보드와 프론트 화면 연동은 별도 구현입니다.

## 관리자 대시보드

`GET /api/spaces/{spaceId}/manager-dashboard`는 해당 스페이스 MANAGER가 팀 구성·작업 진행·산출물·평가 제출 현황을 확인하는 조회 API입니다. 세션 인증을 사용하며 GET에는 CSRF 헤더가 필요하지 않습니다. 변경 권한을 추가하지 않으므로 팀 가입 결정·작업 수정·완료 승인은 기존 팀 권한을 따릅니다.

`teamId`를 생략하면 팀별 요약을 ID 오름차순으로 반환하고 `members` 필드를 생략합니다. 같은 스페이스의 팀을 지정하면 해당 팀과 현재 APPROVED 전원의 수행 집계를 반환합니다. 팀 필터를 적용해도 전체 팀 수·미소속 USER 수는 유지합니다. 미소속 수에는 PENDING 신청자를 포함하고 MANAGER는 제외합니다. 대기 신청은 팀빌딩 종료 후 남은 PENDING도 포함합니다.

팀 진행률은 팀 홈과 같은 DONE 가중치/전체 가중치이며 작업이 없으면 null입니다. 팀 전체 미완료 지연에는 승인 대기를 포함하지만 개인 수행 지연은 TODO/IN_PROGRESS만 셉니다. 활동 정체는 IN_PROGRESS의 마지막 활동이 48시간 이상 지난 경우입니다. `hasMinimumMembers`는 승인 인원2명 이상만 나타내며 동결·마감·개별 작업 권한을 대신하지 않습니다. 모든 집계는 하나의 읽기 스냅샷에서 계산하며 조회로 활동이나 회차 상태를 변경하지 않습니다.

평가 제출 집계는 PR #70의 고정 참여자와 최종 제출 시각을 사용합니다. 저장 상태가 OPEN이고 대시보드 asOf가 closesAt 이상이면 응답에는 CLOSED를 표시하며, DRAFT와 저장 상태·버전은 변경하지 않습니다. DRAFT는 세 제출 건수0·평가 예정, OPEN/CLOSED는 최종 제출한 사람 수를 계산하며 임시 응답·대상별 응답 수를 포함하지 않습니다. 평가 원문·평가자·개별 점수를 노출하지 않습니다. 각 팀의 `reportId`·`reportStatus`를 실제 리포트에 연결합니다. 미생성은 두 필드 모두 null, 생성된 리포트는 실제 ID와 UNPUBLISHED/PUBLISHED를 반환합니다. 전체·팀 선택 조회에 같은 계약을 적용하고 리포트 내용은 기존 상세 API에서 조회합니다. 관리자 팀원별 작업 상세는 전용 수행 조회 API에서 제공하며 프론트 화면·운영 배포는 별도입니다. 필드·오류·산식은 [관리자 대시보드 명세](https://app.notion.com/p/3e921f76795a811ea9cec865bcb53cb7)를 따릅니다.

`GET /api/teams/{teamId}/members/{userId}/contributions`는 같은 스페이스 MANAGER에게 현재 APPROVED 팀원의 담당 작업·본인 배분/수행 설명·작업 버전·연결 산출물 요약을 제공합니다. 담당 작업이 없으면 빈 배열이며 작업과 자료는 같은 DB 읽기 스냅샷에서 조회합니다. 다른 담당자의 설명·평가 원문·파일 내부 경로를 추가하지 않고 기존 팀 전용 작업 상세·수정·승인 권한을 유지합니다. 산출물 원본은 기존 조회·다운로드 API의 권한을 따릅니다. 상세 계약은 [관리자 팀원별 수행 작업 조회 명세](https://app.notion.com/p/3ef21f76795a81379b97cb4561af1187)를 따릅니다.

## 리소스 응답과 리포트 생성 계약

스페이스 생성·참여·상세 조회·기간 수정은 SpaceResponse를 반환합니다. 팀 생성·부리더 변경·상세 조회는 TeamDetailResponse를 반환하며 목록은 요약 응답을 유지합니다.

평가 회차의 마감과 작업 집계 기준은 FINAL closesAt 하나를 사용합니다. 리포트는 해당 팀의 입력 확정 후 `POST /api/teams/{teamId}/report`로 한 번 생성하며 최초201, 반복 요청은 저장된 결과를200으로 반환합니다. 같은 경로의 GET으로 조회하고 스페이스 관리자가 `POST /api/reports/{reportId}/publish`로 공개합니다. 리포트 상태는 UNPUBLISHED/PUBLISHED이며 생성 결과는 불변입니다. 리포트 재계산·리포트 버전·요청 본문은 제공하지 않습니다. 평가 회차와 작업·산출물의 수정 버전 검사는 유지합니다.

두 회차가 DB에 CLOSED로 저장되고 해당 팀의 고정 구성원 전원이 최종 제출해야 생성·공개할 수 있습니다. 다른 팀의 미제출은 차단 조건이 아닙니다. 마감 정리 전 저장 OPEN은 생성하지 않으며, 마감 직전 진행 중인 작업 변경이 끝난 뒤 입력을 읽습니다. 생성과 공개는 팀당 직렬화하고 같은 요청을 반복해도 ID·계산 결과·생성/공개 시각을 바꾸지 않습니다.

최신 승인 시각이 cutoff 이하인 DONE 작업의 가중치·담당 배분으로 작업 기여70%, MID10%, FINAL20%를 계산합니다. 중간 반올림 없이 최종 소수1자리를 최대 나머지 방식으로 보정해 합계100.0을 유지합니다. AI 검토·파일 등록 수·개인 수행 설명 길이는 산식에 포함하지 않습니다. 상세 산식과 오류는 [리포트 도메인 계약](https://app.notion.com/p/3e921f76795a81e3811cf8487cab086a)을 따릅니다.

MANAGER는 비공개/공개 리포트와 모든 구성원의 산정 요약을 조회하고, 현재 APPROVED 팀원은 공개된 리포트에서 전체 최종 비율과 본인 산정 요약만 조회합니다. 리포트 없음·팀원에게 비공개인 경우는200 JSON null입니다. 생성 당시 이름·계산 입력·결과를 고정하며 평가자별 점수·사유·수행 설명·산출물 원문 사본은 리포트에 넣지 않습니다. 대시보드는 리포트 ID·공개 상태만 연결하며 생성·공개 가능 여부는 각 변경 API가 최종 검사합니다.

## 관리자 팀별 동료 평가 상세 조회

`GET /api/evaluation-rounds/{roundId}/teams/{teamId}/responses`는 해당 스페이스 MANAGER에게 마감된 MID/FINAL의 최종 제출 평가 원문을 제공합니다. 팀 전원 제출이나 리포트 생성·공개를 요구하지 않으며, 고정 참여자 기준 제출 의무·제출·미제출 인원과 평가자별 대상 응답을 구분합니다. 임시 저장은 제외하고 조회 시점의 이름·네 점수·사유·최종 제출 시각을 반환합니다.

DB에 저장된 CLOSED만 허용하고 DRAFT/OPEN은 `409 ROUND_NOT_CLOSED`로 응답합니다. 화면의 마감 표시만으로 조회하지 않으며 GET이 회차를 마감하거나 감사 기록·평가 원문 사본을 추가하지 않습니다. 일반 팀원에게는 원문을 제공하지 않고 대시보드·중간 피드백·리포트의 기존 공개 범위를 유지합니다. 필드·오류·정렬 계약은 [관리자 팀별 동료 평가 상세 명세](https://app.notion.com/p/3f921f76795a8175958bf3ff71a13fd7)를 따릅니다.

## 팀·평가 응답 계약

- 팀원 역할은 `role: LEADER / DEPUTY / MEMBER` 하나로 표현합니다. 팀 상세의 leaderId/deputyId와 일치합니다.
- 팀 삭제 요청 응답은 `id`, `teamId`, `status`, `version`, `requestedBy`, `requestedAt`, `canDelete`, `taskCount`, `deliverableCount`, `members`, `workFrozen`입니다. 동의 대상 수와 동의 수, 본인 동의 여부는 같은 응답의 `members[].decision`에서 계산합니다. `canDelete`는 호출자의 리더 권한과 구성 동결까지 서버가 판단합니다.
- 중간 피드백 목표 응답은 `roundId`, `teamId`, `asOf`, `members`입니다. 마감 후 불변인 피드백 조회에는 회차 버전을 제공하지 않습니다. 평가 회차 일정 수정의 version/expectedVersion은 유지합니다. 중간 피드백 백엔드 API는 main에 구현되어 있습니다.

## 평가 일정과 마감 표시

회차 일정 수정은 DRAFT와 OPEN 모두 MID 마감이 FINAL 시작보다 늦지 않도록 검사합니다. OPEN은 시작 시각을 유지하고 기존 마감 전에 미래의 마감으로만 조정할 수 있습니다. MID 마감과 FINAL 시작이 같으면 허용합니다. 충돌은 `409 EVALUATION_SCHEDULE_CONFLICT`이며 일정·버전·참여자·기존 평가·감사 기록을 변경하지 않습니다.

회차 목록은 요청 기준 시각을 한 번 정하고 저장 상태가 OPEN이며 `현재 시각 >= closesAt`이면 응답에 CLOSED를 표시합니다. DRAFT는 기한이 지나도 DRAFT를 유지합니다. 이 표시는 DB 상태·version·평가 데이터를 변경하지 않습니다. DB의 OPEN→CLOSED 전환은 기존30초 주기 마감 워커가 처리하고, 그 전에도 실제 마감 시각부터 제출·업무 변경을 차단합니다. 관리자 대시보드의 회차 표시도 같은 기준을 사용합니다.

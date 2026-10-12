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
  `INSUFFICIENT_TEAM_MEMBERS`, `CONTRIBUTION_DESCRIPTION_REQUIRED`이며 가능하면 null입니다.
  AI 활성화 시 마지막에 평가 자료를 검사하며 `EVALUATION_DELIVERABLE_REQUIRED`, `EVALUATION_INPUT_INVALID`,
  `EVALUATION_INPUT_LIMIT_EXCEEDED`도 반환합니다. 생성 시에는 자료가 필요하지 않습니다.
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
AI·리포트와 팀 전원 동의 전체 삭제의 연동은 해당 도메인 구현 단계에서 연결합니다.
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
파일 교체는 내용 동일 여부를 비교하지 않고 작업 활동으로 기록합니다. 원본 저장 지원과 모델의 평가 지원은 별개입니다. PDFBox 의존성은 없습니다.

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
  별도 `message`나 `reviewerId`를 받지 않습니다. 검토자는 기존 작업 설명·개인 수행 설명·최신 연결 산출물을 확인합니다.
- 비담당 승인자를 자유롭게 선택하고, 전원 담당이면 리더/부리더만 예외 후보로 허용합니다.
  요청자와 승인자는 달라야 합니다. 요청에 NON_ASSIGNEE/ALL_ASSIGNED_LEADER/ALL_ASSIGNED_DEPUTY·reviewerId·요청 전 Task version을 고정합니다.
  이후 부리더 교체만으로 대기 요청의 승인자를 바꾸지 않습니다. 결정 시에도 같은 팀 APPROVED·고정 reviewerId를 검사합니다.
- 완료 요청으로 작업 PENDING_APPROVAL·승인 요청 PENDING을 함께 생성합니다. 작업당 PENDING은 하나입니다.
  승인으로 DONE·APPROVED·AI 예약·감사 기록을 함께 저장하며, 반려로 IN_PROGRESS·REJECTED·반려 사유를 함께 저장합니다.
  어느 필수 저장이 실패해도 해당 요청 전체를 롤백합니다. 승인 자체가 AI 호출 완료를 기다리지 않습니다.
- 같은 최종 결정을 반복하면 기존 결과를 반환하고 버전·감사·AI 예약을 다시 만들지 않습니다. 반대 결정은 409 APPROVAL_ALREADY_DECIDED입니다.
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

### 마이그레이션·AI 연동 범위·검증

V11은 기존 작업·배분·산출물을 보존하고 수행 설명 열, task_approvals, outbox_events를 추가합니다.
아웃박스는 승인 ID별 유일한 TASK_APPROVED 예약이며 QUEUED/attempts=0으로 시작합니다. 연결 승인에서 작업을 조회하며 별도의 payload와 멱등 키는 저장하지 않습니다.
AI 입력 사본은 복제하지 않습니다. 다음 절의 AI 공통 기능은 평가 저장·워커·자동 재시도·조회까지 연결합니다.
AI 기본 설정은 비활성화이므로 완료 승인만 처리하며 AI 아웃박스와 평가 레코드를 생성하지 않습니다.

ApprovalIntegrationTest와 ApprovalHttpIntegrationTest는 완료 요청·결정·이력·권한·반려 사유·중복 처리·원자성을 검증합니다.

## AI 평가와 OpenAI 제공자 연동

실제 모델의 평가 일관성 검증은 [전용 실행 도구와 샘플](evals/ai-consistency/README.md)을 사용합니다. `./gradlew aiConsistencyEval --args='--dry-run'`은 무료 입력 점검이고, `./gradlew aiConsistencyEval --args='--model=gpt-6-luna'`는 최대 40회의 유료 평가입니다. 운영 DB나 서버 실행 없이 기존 클라이언트와 결과 검증기를 사용하며 일반 테스트에서는 실행되지 않습니다.

`GET /api/tasks/{taskId}/ai-evaluation`은 현재 APPROVED 담당자·스페이스 MANAGER·직전 완료 승인의 현재 APPROVED 고정 승인자만 조회합니다.
작업 없음은 `TASK_NOT_FOUND`, 평가 없음은 `AI_EVALUATION_NOT_FOUND`이며 조회에서 평가를 만들거나 재실행하지 않습니다.
PENDING/PROCESSING/NEEDS_REVIEW의 score는 null, COMPLETED에만 0~100의 유효한 점수를 반환합니다.

평가 제공자는 OpenAI, 모델은 GPT-6 Luna(`gpt-6-luna`)입니다. `OpenAiEvaluationClient`가 Responses API를 호출하며 `AI_EVALUATION_ENABLED=false`가 기본입니다. 활성화에는 `OPENAI_API_KEY`와 모델 설정이 필요하고 미지원 파일 형식을 평가 가능으로 설정하면 시작을 거부합니다.
작업 제목·설명·TEXT·연결 FILE 원본을 전달하며 공통 프롬프트와 엄격한 JSON 스키마를 사용합니다. 추론 수준은 `medium`, PDF 상세도는 `low`, `OPENAI_MAX_OUTPUT_TOKENS` 기본값은 8192입니다. 파일은 산출물 ID를 이름으로 쓰고 Base64로 직접 전송하며 서버 문서 변환·공개 URL·Files API 업로드·외부 도구 실행은 하지 않습니다. 요청의 `store=false`는 응답 저장 설정이며 제공자의 모든 데이터 보존을 없애는 설정은 아닙니다.
연결·시간 초과, HTTP 408/409/429 호출 제한/5xx는 `UPSTREAM_UNAVAILABLE`로 기존 최대 3회 기술 재시도를 적용합니다. HTTP 429의 잔액·요금·사용 한도 부족(`credit_balance_exhausted`, `organization_spend_limit_exceeded`, `project_spend_limit_exceeded`, `organization_usage_limit_exceeded`, `insufficient_quota` 코드 또는 `insufficient_quota` 유형)과 그 외 HTTP 실패는 `PROVIDER_REQUEST_REJECTED`로 첫 실패에 `NEEDS_REVIEW`·null 점수로 종료합니다. 운영자가 설정·권한·잔액 또는 요청을 확인해야 하며 자동·담당자 수동 재시도 대상이 아닙니다.
HTTP 200의 `failed` 응답도 오류 코드로 구분합니다. `server_error`, `rate_limit_exceeded`, `vector_store_timeout`은 기술 재시도하며 다른 명시된 코드는 제공자 거절입니다. 오류 코드가 없는 failed 응답과 불완전·거절·잘못된 모델 출력은 `OUTPUT_VALIDATION_FAILED`로 기존 최대 3회 검증 재시도를 적용합니다. HTTP 429 오류 본문을 해석할 수 없으면 상태 코드 기준의 제한된 기술 재시도를 유지합니다. 제공자 내부 자동 재시도는 없으며 완료된 단일 모델 결과만 기존 검증기로 검증합니다. 키와 외부 오류 본문은 로그·API 응답에 노출하지 않습니다. 분류 기준은 [OpenAI 공식 오류 문서](https://developers.openai.com/api/docs/guides/error-codes)를 따릅니다.
실행 서버의 비공개 `.env`에 `OPENAI_API_KEY`를 설정한 뒤 실모델 검증을 완료하고 `AI_EVALUATION_ENABLED=true`로 활성화합니다. `AI_SUPPORTED_EXTENSIONS`는 검증한 형식만 쉼표로 나열합니다. API 입력 지원 범위는 TXT/MD/PDF/DOC/DOCX/PPT/PPTX/XLS/XLSX이며 HWP/HWPX는 업로드·교체·평가 설정에서 지원하지 않습니다. Word 문서는 텍스트만 추출하며 삽입된 이미지·차트는 평가 입력에 포함되지 않습니다. PDF의 낮은 상세도, 오피스의 그림·차트 누락, 스프레드시트의 시트별 첫 1,000행 중심 처리 때문에 업로드 성공을 전체 자료 평가 가능으로 간주하지 않습니다.
비활성화 중에는 완료 승인만 처리하며 AI 아웃박스·평가 레코드를 생성하지 않습니다. 활성화 이후 승인된 작업부터 평가를 예약하며 이전 예약의 메타데이터를 보완하는 호환 로직은 제공하지 않습니다.
테스트에서는 평가 클라이언트 또는 로컬 HTTP 제공자를 대체해 원본 전송·활성화 흐름·자동 재시도·결과를 검증합니다. 실제 계정의 모델 접근·실파일 해석·품질·가격 검증과 구분합니다. 제공자 구현의 공식 계약은 [파일 입력](https://developers.openai.com/api/docs/guides/file-inputs), [Structured Outputs](https://developers.openai.com/api/docs/guides/structured-outputs), [GPT-6 Luna](https://developers.openai.com/api/docs/models/gpt-6-luna)를 참고합니다.

별도 실제 계정 검증에서 GPT-6 Luna의 TEXT·TXT·MD·내용 있는 PDF가 COMPLETED 응답과 서버 점수 검증을 통과했고 빈 PDF는 DOCUMENT_UNREADABLE·null 점수로 반환했습니다. 한 예시의 동일한 한국어 내용도 TEXT 87.5·TXT 72.5·MD 85로 달랐으므로 호출 성공을 점수 일관성 검증으로 간주하지 않습니다. PDF는 영문 예시로 확인했습니다. 워드·파워포인트·엑셀 원본, 반복 편차·인용 정확성·비용 벤치마크는 미완료이며 자동 평가는 기본 비활성화를 유지합니다.

평가·아웃박스는 `AiEvaluation`·`AiEvaluationOutboxEvent` 엔티티와 `JpaRepository`를 사용합니다. 선점·조건부 갱신·중복 평가 예약 차단은 Repository의 native query로 처리하며 일괄 갱신에는 flush·clear를 적용합니다. Service는 권한·평가/재시도 흐름·트랜잭션 경계를 담당하며 팀→아웃박스 잠금 순서를 유지합니다. AI/아웃박스의 `JdbcTemplate`과 수동 DB 행 매핑은 제거했습니다.

평가 결과 저장과 실패 처리는 팀·아웃박스 잠금 확보 후의 현재 시각으로 실행 만료를 확인합니다. 잠금 대기 중 만료된 응답은 상태와 결과를 변경하지 않습니다. 모델 응답은 단일 JSON이어야 하며 뒤에 텍스트나 다른 JSON이 있으면 `OUTPUT_VALIDATION_FAILED`로 처리합니다. 승인 시 평가 자료 오류는 409 `EVALUATION_DELIVERABLE_REQUIRED` / `EVALUATION_INPUT_INVALID` / `EVALUATION_INPUT_LIMIT_EXCEEDED`로 안내하고 승인·완료·평가 예약·감사를 함께 롤백합니다. 예상하지 못한 워커 오류는 작업·평가·예약 ID와 예외 클래스만 로그에 기록합니다.

### 담당자 수동 기술 재시도

`POST /api/tasks/{taskId}/ai-evaluation/retry`는 URL의 작업 ID와 사용자 세션·CSRF로 요청합니다. 본문과 Content-Type 지정은 필요하지 않으며 전달된 본문은 사용하지 않습니다. 모델·점수·작업 내용은 요청 본문으로 변경할 수 없습니다.
현재 APPROVED 팀원이면서 해당 작업의 담당자인 사용자만 호출할 수 있습니다. 조회 권한만 있는 MANAGER·비담당 승인자·리더는 재시도할 수 없습니다.
DONE 작업의 `NEEDS_REVIEW` 중 `UPSTREAM_UNAVAILABLE` / `OUTPUT_VALIDATION_FAILED`만 재예약합니다.

- 성공은 **202 Accepted**와 `PENDING`의 기존 `AiEvaluationResponse`입니다. 평가 ID·승인 ID·createdAt·모델·예약 당시 입력 정책을 유지합니다. score/reason/failureCode는 null, criteria/unverified는 빈 배열입니다.
- 대기·처리 중은 409 `AI_EVALUATION_IN_PROGRESS`, 성공 결과는 409 `AI_EVALUATION_ALREADY_COMPLETED`, 자료 실패·제공자 거절·DONE이 아닌 작업은 409 `AI_EVALUATION_NOT_RETRYABLE`입니다. 작업/평가 없음은 404, 권한 없음은 403, 잘못된 taskId는 400입니다.
- 팀 삭제 요청 중은 409 `TEAM_DELETION_IN_PROGRESS`입니다. 스페이스 기간 종료와 팀 인원 감소로 기존 승인 작업의 기술 복구를 차단하지 않습니다. 수정 제한과 승인 상태는 그대로 유지합니다.
- 팀 생명주기 잠금 뒤 기존 승인별 아웃박스를 잠가 평가 상태 초기화·동일 행 재예약·`AI_EVALUATION_RETRY_REQUESTED` 감사를 함께 커밋합니다. 공동 담당자의 동시 요청은 하나만 예약하며 나머지는 409입니다. 실행 시 새 lease token을 발급해 이전 실행 응답이 결과를 덮어쓰지 못하게 합니다.
- 외부 호출은 커밋 이후 워커에서 실행합니다. 새 실행 주기에도 최초+자동 2회, 1분/5분 대기를 적용합니다. AI 비활성화 중 기존 기술 실패는 PENDING으로 예약할 수 있지만 워커는 활성화 전까지 실행하지 않습니다. 첫 평가를 새로 생성하지 않습니다.
- 원본 접근·실제 크기 검사는 유지하며 파일 해시는 사용하지 않습니다. 같은 크기의 내용 변경을 감지하는 기능은 없습니다. 자료 재작업·FINAL 마감·리포트 연동은 해당 도메인 구현 후 연결할 후속 계약입니다.

테스트는 확정된 API 명세와 도메인 계약의 입력·응답·권한·상태·오류·원자성을 기준으로 작성합니다. 산출물·파일 메타데이터·AI 평가·승인 이력 응답은 현재 명세의 필드 목록과 일치하는지 검증합니다. 이전 DB 구조에서의 데이터 이전이나 폐기된 필드명은 테스트 기준으로 사용하지 않습니다. 리팩토링·JPA 전환·클래스 및 컬럼 변경 자체를 확인하는 테스트는 작성하지 않습니다. 전체 **296개 테스트, 실패/오류/건너뜀 0개**와 bootJar를 통과했습니다. 수동 재시도는 PostgreSQL 동시 요청·감사/예약 롤백·이전 실행 응답 차단 및 실제 HTTP 세션·CSRF 흐름을 검증했으며 실제 OpenAI 호출은 하지 않았습니다.

저장·예약·워커·입력/결과 검증·조회·파일 지원·운영 설정과 후속 범위는 [AI 평가 도메인 계약](https://app.notion.com/p/3e921f76795a81b9b4eff5aa18ac4867)을 참고하세요.
동시 완료 요청·동시 승인/반려·동일 결정·수행 설명/연결 자료 변경 경합·감사/아웃박스 롤백·역할 변경 후 검토자 고정과
실제 HTTP 세션/CSRF·공동 수행 설명·multipart 파일 교체·반려·재요청·승인·최신 다운로드를 확인했습니다.
Google 응답은 테스트에서 대체했습니다. main 병합·운영 DB 이전·EC2 배포·실제 Google 로그인은 이번 검증에 포함하지 않습니다.

AI 평가 응답은 항목별 `criteria[].evidence`로 근거를 제공하고 전체 요약은 `reason`, 확인하지 못한 사실은 `unverified`로 제공합니다.

### 개발 단계의 현재 계약 적용

V16은 승인자 필수, TEXT/FILE 유형, 허용 파일 형식을 DB에서도 강제합니다. 이미 적용된 Flyway 파일은 변경하지 않으며 구형 URL·이미지·승인자 미지정 데이터를 자동 변환하거나 삭제하지 않습니다. 해당 데이터가 남아 있으면 적용 전에 개발 DB를 정리하거나 새 DB로 초기화해야 합니다.

V17은 AI 평가의 전체 입력 해시 열을 제거합니다. 승인대기·완료 상태의 수정 제한으로 자료를 고정하고 재시도 시 현재 연결 자료를 읽습니다. 평가 입력 전체의 해시나 TEXT 본문 해시는 생성하지 않습니다.

V18은 AI 평가와 스페이스 정책의 프롬프트·평가 기준 버전 열을 제거합니다. API 응답과 평가 클라이언트에도 두 버전을 전달하지 않으며 `src/main/resources/ai/task-quality.txt`의 프롬프트와 네 항목·0~4 수준·40/30/20/10 가중치 한 종류만 사용합니다.

V19는 평가 입력 목록·스페이스별 정책·시도별 상세 이력과 아웃박스 payload_json/idempotency_key를 제거합니다. 새 평가는 서비스 공통 모델·입력 설정을 사용하며, 기존 예약과 자동 재시도는 예약 당시 모델·입력 한도를 유지합니다. 중복 예약은 approval_id UNIQUE로 차단하고 재시도 횟수·대기 시각·lease·최종 실패 사유는 유지합니다. PDF 업로드 테스트는 정적 PDF 파일을 사용하며 PDFBox 의존성은 없습니다.

V20은 산출물의 sha256 열을 제거하고 TEXT/FILE 저장 제약을 갱신합니다. 업로드와 AI 평가에서 파일 해시를 계산·저장·비교하지 않으며 응답에도 포함하지 않습니다. 평가 입력을 읽을 때 파일 접근 가능 여부와 실제 크기가 저장된 크기와 같은지 확인합니다.

## 리소스 응답과 리포트 생성 계약

스페이스 생성·참여·상세 조회·기간 수정은 SpaceResponse를 반환합니다. 팀 생성·부리더 변경·상세 조회는 TeamDetailResponse를 반환하며 목록은 요약 응답을 유지합니다.

미구현 평가 회차의 마감과 작업 집계 기준은 FINAL closesAt 하나를 사용합니다. 리포트는 모든 입력 확정 후 POST /api/teams/{teamId}/report로 한 번 생성하며, 반복 요청은 저장된 결과를 반환합니다. GET의 같은 경로에서 상세를 조회하고, 관리자가 POST /api/reports/{reportId}/publish로 공개합니다. 리포트 상태는 UNPUBLISHED/PUBLISHED이며 생성 결과는 불변입니다. 리포트 재계산·리포트 버전·공개 요청 본문은 제공하지 않습니다. 평가 회차와 작업·산출물의 수정 버전 검사는 유지합니다.

## 팀·평가 응답 계약

- 팀원 역할은 `role: LEADER / DEPUTY / MEMBER` 하나로 표현합니다. 팀 상세의 leaderId/deputyId와 일치합니다.
- 팀 삭제 요청 응답은 `id`, `teamId`, `status`, `version`, `requestedBy`, `requestedAt`, `canDelete`, `taskCount`, `deliverableCount`, `members`, `workFrozen`입니다. 동의 대상 수와 동의 수, 본인 동의 여부는 같은 응답의 `members[].decision`에서 계산합니다. `canDelete`는 호출자의 리더 권한과 구성 동결까지 서버가 판단합니다.
- AI 평가 항목 응답은 `code`, `maxPoints`, `points`, `reason`, `evidence`입니다. 모델의 내부 평가 단계는 0~4이며 서버 점수 계산은 그대로 유지합니다. 사용자 화면에는 점수와 배점을 표시합니다.
- 중간 피드백 목표 응답은 `roundId`, `teamId`, `asOf`, `members`입니다. 마감 후 불변인 피드백 조회에는 회차 버전을 제공하지 않습니다. 평가 회차 일정 수정의 version/expectedVersion은 유지합니다. 중간 피드백 백엔드 API는 아직 미구현입니다.

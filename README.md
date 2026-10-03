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
  담당자 교체는 기존 배분을 삭제한 후 새 배분을 저장하며 하나의 트랜잭션으로 처리합니다.

팀빌딩 기간과 구성 동결, PUBLIC/PRIVATE 제거, 목표 스페이스 목록·상세 DTO,
작업 역할별 수정·expectedVersion 계약·상세/삭제, 산출물 등은 후속 단계입니다.
PUT·DELETE의 CORS 허용이 해당 업무 API 구현을 의미하지는 않습니다.

통합 테스트는 각 테스트 전후에 테스트 DB의 스페이스·팀·작업·사용자·세션 데이터를 정리합니다.
V6→V7 이전 테스트는 별도 스키마에서 UTC와 America/New_York 연결을 사용해 값과 null 보존을 확인합니다.

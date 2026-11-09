# 인증과 세션

[README로 돌아가기](../README.md) · [인증 API와 연동 예제](api.md#인증-api)

## 인증 구조

Google Identity Services의 **팝업 authorization code 방식**을 사용합니다.
프론트엔드가 받은 코드를 백엔드가 Google 토큰으로 교환하고, 검증한 `sub`로 사용자를 생성하거나 갱신합니다.
이후 인증은 `FAIRPLAY_SESSION` HttpOnly 쿠키와 PostgreSQL 세션으로 처리합니다.

- 사용자 필드: `id`, `googleSubject`, `email`, `name`, `createdAt`, `updatedAt`, `lastLoginAt`
- `googleSubject`는 이메일과 별개인 고유 문자열입니다. 같은 계정은 이메일이 바뀌어도 같은 사용자로 유지됩니다.
- 프로필 이미지와 Google access/refresh token은 저장하거나 API 응답에 포함하지 않습니다.
- 세션에는 로컬 사용자 ID와 기본 인증 권한을 저장합니다. `/api/me`는 DB에서 최신 프로필을 조회합니다.
- 로그아웃은 현재 세션만 종료합니다. Google 계정 자체의 로그아웃이나 연결 해제는 수행하지 않습니다.

## 세션과 CSRF

로그인 전에 `GET /api/auth/csrf`로 세션에 연결된 CSRF 토큰을 발급받습니다. 로그인 성공 시 세션 ID가 교체되고 기존 CSRF 토큰이 폐기되므로 변경 요청 전에 다시 발급받습니다. 보호된 조회 API는 로그인 세션을 사용하며, 변경 API는 같은 세션의 CSRF 토큰을 헤더로 받습니다. 기본 세션 만료는 마지막 사용 후 30분이며, 만료된 세션은 정리되기 전에도 인증에 사용할 수 없습니다.

Spring Security에서 세션과 CSRF를 검증한 뒤, 서비스 계층에서 요청한 리소스의 스페이스·팀 소속과 역할을 확인합니다. 예를 들어 해당 스페이스 관리자는 팀 작업 목록과 상세를 읽을 수 있고, 작업 수정과 완료는 팀 내 역할과 담당 여부에 따라 판단합니다.

## Google Console 설정

1. Google Cloud 프로젝트에서 OAuth 동의 화면과 테스트 사용자를 설정합니다.
2. **웹 애플리케이션** 유형의 OAuth 클라이언트를 생성합니다.
3. 승인된 JavaScript 원본에 프론트엔드 origin을 등록합니다. 로컬 예시는 `http://localhost:5173`입니다.
4. 백엔드에 클라이언트 ID·비밀키를 설정하고 프론트엔드에는 클라이언트 ID만 전달합니다.
5. `GOOGLE_REDIRECT_URI`는 팝업을 실행하는 프론트엔드 origin과 맞춥니다. 예: `https://app.example.com`.

이 구현은 `ux_mode: 'popup'` 전용입니다. `postmessage`나 백엔드의 `/api/auth/google` 주소를 redirect URI로 사용하지 않습니다.
Google의 [팝업 코드 교환 안내](https://developers.google.com/identity/oauth2/web/guides/use-code-model)에 따라 호출 페이지의 origin을 사용합니다.
리다이렉트 UX를 도입하려면 callback 및 OAuth state 검증을 별도로 설계해야 합니다.

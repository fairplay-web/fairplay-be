# API와 프론트엔드 연동 계약

[README로 돌아가기](../README.md)

## 인증 API

로그인 방식과 세션 설정은 [인증과 세션](auth.md)에 정리합니다.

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

스페이스·팀 계약은 다음 절에, 작업 완료와 재수정 규칙은 [작업 도메인](domain.md#작업-완료와-재수정)에 정리합니다.
작업·산출물·개인 수행 설명과 평가 회차의 구성 동결을 연동합니다.
PUT·DELETE의 CORS 허용이 해당 업무 API 구현을 의미하지는 않습니다.

통합 테스트는 각 테스트 전후에 테스트 DB의 스페이스·팀·작업·사용자·세션 데이터를 정리합니다.
신규 DB와 기존 V33 DB에서 V34 적용, 한국 일시·null·스냅샷·종일 날짜 보존을 별도로 확인합니다.

## 스페이스·팀 계약 — 2단계

스페이스·팀 API는 사용자 세션이 필요하며, 변경 요청에는 CSRF 토큰도 필요합니다.

| 경로 | 권한 |
| --- | --- |
| `GET /api/spaces/{spaceId}` | 스페이스 회원 |
| `PATCH /api/spaces/{spaceId}/team-building-period` | 스페이스 MANAGER |
| `GET /api/teams/{teamId}` | 해당 스페이스 회원 |
| `GET /api/teams/{teamId}/members` | 해당 팀 APPROVED 또는 스페이스 MANAGER |
| `GET /api/teams/{teamId}/applications?status=PENDING` | 해당 팀리더, PENDING/APPROVED/REJECTED 필터 |
| `POST /api/teams/{teamId}/applications` | 해당 스페이스 회원 |
| `PATCH /api/team-applications/{applicationId}` | 해당 팀리더. 본문 `{"status":"APPROVED"}` 또는 `{"status":"REJECTED"}` |
| `DELETE /api/teams/{teamId}/applications/me` | 해당 스페이스 회원. 본인의 대기 신청 취소 |

- 가입 신청·재신청, 승인·거절, 취소가 성공하면 모두 본문 없이 `204 No Content`를 반환합니다. 팀리더는 신청 목록에서 신청 ID와 상태를 확인할 수 있습니다.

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

## 팀 홈 본인 작업 현황

`GET /api/teams/{teamId}/my-work-summary`는 현재 APPROVED 팀원에게 팀 전체 진행률과 본인의 담당·완료 비중, 담당분 완료율, 수행 지연 건수를 반환합니다. 로그인 세션으로 본인을 식별하며 GET에는 CSRF 헤더가 필요하지 않습니다. 리더도 본인 지표만 조회하고 MANAGER 역할만으로는 접근할 수 없습니다.

기존 작업·담당 배분에서 가중치를 작업당 한 번 합산하며 DONE만 완료로 집계합니다. 본인 수행 지연은 `dueAt < asOf`인 TODO/IN_PROGRESS/REVISING을 포함합니다. 팀 작업이 없으면 네 비율은 null이며, 팀 작업은 있지만 본인 담당이 없으면 담당·완료 비중은 0이고 담당분 완료율은 null입니다. 완료·가중치·배분이 바뀌면 현재 지표도 달라집니다.

팀 존재·승인 소속과 집계는 하나의 읽기 스냅샷에서 확인합니다. 집계 저장 테이블·내용 사본·쓰기/행 잠금과 조회에 따른 활동 갱신은 추가하지 않습니다. 1인 팀·팀빌딩 종료·구성 고정·팀 삭제 동결 중에도 현재 승인 팀원의 조회를 허용합니다. 응답 11필드와 오류·산식은 [팀 홈 API 명세](https://app.notion.com/p/3ef21f76795a81bb8a44c21cb86ddf16)를 따릅니다. 관리자 대시보드와 프론트 화면 연동은 별도 구현입니다.

## 팀 자료 검색

단일 질문 요청과 답변·출처 응답, 스페이스 관리자 조회 권한은 [팀 자료 검색 계약](rag.md#팀-자료-질문과-검색-준비)을 따릅니다.

## 작업 예상 시간과 자동 가중치

작업 생성 `POST /api/teams/{teamId}/tasks`는 필수 정수 필드 `estimatedMinutes`를 받습니다. 작업 수정 `PATCH /api/tasks/{taskId}`에서도 같은 필드를 사용하며 생략하면 기존 값을 유지합니다. 단위는 분이고 최소 30분, 30의 배수여야 합니다. 정수 범위에서 최대 입력값은 2,147,483,640분입니다. 문자열·소수·boolean·null 등의 잘못된 필드 형식은 400 `INVALID_REQUEST`, 30분 미만이나 30의 배수가 아닌 정수는 400 `INVALID_TASK_ESTIMATED_MINUTES`입니다. 생성에서 필드를 생략하면 400 `INVALID_REQUEST`입니다.

예상 시간은 작업 전체의 총 투입시간입니다. 두 담당자가 각각 1시간씩 수행한다면 120분으로 입력하고, 서버가 가중치 4를 계산합니다. 가중치 계산식은 `estimatedMinutes / 30`입니다. 예상 시간에 담당자별 배분율을 곱해 개인의 작업량을 계산합니다. 작업의 시작일·마감일 간격은 달력 일정으로 사용하며 예상 투입시간과 별도로 관리합니다.

생성·수정 요청의 예시는 다음과 같습니다.

```json
{
  "title": "설문 결과 보고서",
  "description": "문항별 집계와 개선안을 정리합니다.",
  "estimatedMinutes": 120,
  "startAt": "2026-11-11T09:00:00",
  "dueAt": "2026-11-12T18:00:00",
  "assignees": [{"userId": "00000000-0000-4000-8000-000000000001", "allocationPercent": 100}]
}
```

```json
{"expectedVersion": 0, "estimatedMinutes": 180}
```

작업 생성·수정·목록·상세의 TaskResponse와 관리자 팀원별 수행 작업 조회는 `estimatedMinutes`와 계산된 `weight`를 반환합니다. 가중치 요청 입력은 `estimatedMinutes`로 대체하며 서버가 계산합니다. 프론트는 예상 시간 입력을 분 단위 정수로 전송하고, 시간·분 표시로 변환합니다.

예상 시간 수정은 리더 또는 현재 담당자의 기존 작업 편집 권한과 버전 검사를 따릅니다. 완료된 작업은 수정 중으로 전환한 뒤 시간을 바꿀 수 있습니다. FINAL 업무 마감·최소 인원·팀 삭제 동결도 기존 변경 제한을 적용합니다.

저장 기준은 가중치 한 개이며 조회할 때 30을 곱해 예상 시간을 제공합니다. 기존 작업은 저장 가중치 1당 30분으로 해석합니다. 작업 변경 이력에도 계산한 가중치를 기록하므로 중간 평가 마감 현황과 리포트는 해당 기준 시점의 값을 사용합니다. 이미 생성된 리포트는 저장된 계산 결과를 조회합니다.

## 관리자 대시보드

`GET /api/spaces/{spaceId}/manager-dashboard`는 해당 스페이스 MANAGER가 팀 구성·작업 진행·산출물·평가 제출 현황을 확인하는 조회 API입니다. 세션 인증을 사용하며 GET에는 CSRF 헤더가 필요하지 않습니다. 변경 권한을 추가하지 않으므로 팀 가입 결정·작업 수정·완료는 기존 팀 권한을 따릅니다.

`teamId`를 생략하면 팀별 요약을 ID 오름차순으로 반환하고 `members` 필드를 생략합니다. 같은 스페이스의 팀을 지정하면 해당 팀과 현재 APPROVED 전원의 수행 집계를 반환합니다. 팀 필터를 적용해도 전체 팀 수·미소속 USER 수는 유지합니다. 미소속 수에는 PENDING 신청자를 포함하고 MANAGER는 제외합니다. 대기 신청은 팀빌딩 종료 후 남은 PENDING도 포함합니다.

팀 진행률은 팀 홈과 같은 DONE 가중치/전체 가중치이며 작업이 없으면 null입니다. 팀·개인 지연은 TODO/IN_PROGRESS/REVISING에서 집계합니다. 상태별 수에는 revisingTaskCount를 제공하며 활동 정체는 IN_PROGRESS/REVISING의 마지막 활동이 48시간 이상 지난 경우입니다. `hasMinimumMembers`는 승인 인원2명 이상만 나타내며 동결·마감·개별 작업 권한을 대신하지 않습니다. 모든 집계는 하나의 읽기 스냅샷에서 계산하며 조회로 활동이나 회차 상태를 변경하지 않습니다.

평가 제출 집계는 PR #70의 고정 참여자와 최종 제출 시각을 사용합니다. 저장 상태가 OPEN이고 대시보드 asOf가 closesAt 이상이면 응답에는 CLOSED를 표시하며, DRAFT와 저장 상태·버전은 변경하지 않습니다. DRAFT는 세 제출 건수0·평가 예정, OPEN/CLOSED는 최종 제출한 사람 수를 계산하며 임시 응답·대상별 응답 수를 포함하지 않습니다. 평가 원문·평가자·개별 점수를 노출하지 않습니다. 각 팀의 `reportId`·`reportStatus`를 실제 리포트에 연결합니다. 미생성은 두 필드 모두 null, 생성된 리포트는 실제 ID와 UNPUBLISHED/PUBLISHED를 반환합니다. 전체·팀 선택 조회에 같은 계약을 적용하고 리포트 내용은 기존 상세 API에서 조회합니다. 관리자 팀원별 작업 상세는 전용 수행 조회 API에서 제공하며 프론트 화면·운영 배포는 별도입니다. 필드·오류·산식은 [관리자 대시보드 명세](https://app.notion.com/p/3e921f76795a811ea9cec865bcb53cb7)를 따릅니다.

`GET /api/teams/{teamId}/tasks`와 `GET /api/tasks/{taskId}`는 해당 팀의 승인된 팀원과 해당 스페이스 MANAGER가 조회할 수 있습니다. 작업 수정·완료 권한은 [작업 도메인](domain.md#작업-완료와-재수정)을 따릅니다.

`GET /api/teams/{teamId}/members/{userId}/contributions`는 같은 스페이스 MANAGER에게 현재 APPROVED 팀원의 담당 작업·본인 배분/수행 설명·작업 버전·연결 산출물 요약을 제공합니다. 담당 작업이 없으면 빈 배열이며 작업과 자료는 같은 DB 읽기 스냅샷에서 조회합니다. 이 응답은 선택한 팀원의 수행 설명만 포함합니다. 산출물 원본은 조회·다운로드 API의 권한을 따릅니다. 상세 계약은 [관리자 팀원별 수행 작업 조회 명세](https://app.notion.com/p/3ef21f76795a81379b97cb4561af1187)를 따릅니다.

### 관리자 참여자 목록과 제거

`GET /api/spaces/{spaceId}/manager-dashboard/members`의 `team`은 승인된 팀만 표시합니다. `canRemove`는 관리자·팀 리더 여부와 스페이스 구성 잠금 상태를 반영합니다. 참여자가 승인·대기·거절 상태로 소속된 팀 중 하나에 본인 담당 작업이 있으면 `canRemove`는 `false`입니다. 완료된 작업도 포함합니다.

`DELETE /api/spaces/{spaceId}/manager-dashboard/members/{userId}`는 제거 시점에 조건을 다시 확인합니다. 앞선 권한·잠금 검사를 통과한 대상에게 해당 배정이 남아 있으면 `409 SPACE_MEMBER_HAS_DEPENDENCIES`를 반환합니다. 제거에 성공하면 `204 No Content`를 반환합니다.

## 관리자 팀별 동료 평가 상세 조회

`GET /api/evaluation-rounds/{roundId}/teams/{teamId}/responses`는 해당 스페이스 MANAGER에게 마감된 MID/FINAL의 최종 제출 평가 원문을 제공합니다. 팀 전원 제출이나 리포트 생성·공개를 요구하지 않으며, 고정 참여자 기준 제출 의무·제출·미제출 인원과 평가자별 대상 응답을 구분합니다. 임시 저장은 제외하고 조회 시점의 이름·네 점수·사유·최종 제출 시각을 반환합니다.

DB에 저장된 CLOSED만 허용하고 DRAFT/OPEN은 `409 ROUND_NOT_CLOSED`로 응답합니다. 화면의 마감 표시만으로 조회하지 않으며 GET이 회차를 마감하거나 감사 기록·평가 원문 사본을 추가하지 않습니다. 일반 팀원에게는 원문을 제공하지 않고 대시보드·중간 피드백·리포트의 기존 공개 범위를 유지합니다. 필드·오류·정렬 계약은 [관리자 팀별 동료 평가 상세 명세](https://app.notion.com/p/3f921f76795a8175958bf3ff71a13fd7)를 따릅니다.

## 팀·평가 응답 계약

- 팀원 역할은 `role: LEADER / MEMBER` 하나로 표현합니다. 팀 상세의 leaderId와 일치합니다.
- 팀 삭제 요청 응답은 `id`, `teamId`, `status`, `version`, `requestedBy`, `requestedAt`, `canDelete`, `taskCount`, `deliverableCount`, `members`, `workFrozen`입니다. 동의 대상 수와 동의 수, 본인 동의 여부는 같은 응답의 `members[].decision`에서 계산합니다. `canDelete`는 호출자의 리더 권한과 구성 동결까지 서버가 판단합니다.
- `GET /api/teams/{teamId}/mid-feedback`는 중간 평가가 마감되고 해당 팀의 고정 평가 대상자가 모두 최종 제출하면 `roundId`, `teamId`, `asOf`, `workSnapshotAt`, `members`를 반환합니다. `asOf`는 조회 시각이고 `workSnapshotAt`은 작업 현황의 기준인 중간 평가 마감 시각(`closesAt`)입니다. 일반 팀원은 본인 결과만, 해당 스페이스 MANAGER는 팀의 고정 평가 대상자 결과를 조회합니다.
- `members[].workSummary`에는 마감 당시의 완료·진행 중(수정 중 포함)·마감 지연 건수와 팀 완료 작업량 대비 본인의 완료 작업량 비율을 담습니다. 완료 작업량에는 담당 배분을 반영하며 팀 전체 완료 작업량이 0이면 비율은 `null`입니다. 당시 작업 현황을 복원할 수 없는 기존 회차는 동료 평가 결과를 반환하고 `workSnapshotAt`과 `workSummary`를 `null`로 반환합니다. 회차 버전은 일정 수정에 사용합니다.

### 최종 평가 시작과 작업 마감

- FINAL 회차의 `opensAt`은 평가 시작 예정 시각이자 작업 마감 시각입니다. 정각부터 DRAFT 상태에서도 작업·산출물 변경과 AI 검토 요청을 `409 TASK_WORK_CLOSED`로 막습니다. 작업 보드는 `WORK_PERIOD_CLOSED`를 완료 제한 사유로, `/api/me/tasks`와 `/api/me/todos`는 `TASK_WORK_CLOSED`를 업무 제한 사유로 제공할 수 있습니다. 기존 권한으로 조회할 수 있습니다.
- FINAL을 등록하거나 예정 시작 전 일정을 수정할 때 과거의 `opensAt`은 `400 INVALID_ROUND_WINDOW`입니다. 예정 시작에 도달한 FINAL DRAFT의 PATCH는 `opensAt`을 생략하고 미래의 `closesAt`과 `expectedVersion`을 보냅니다. `opensAt`을 보내면 `400 INVALID_REQUEST`입니다.
- 평가 작성·신규 제출은 워커가 실제 개방한 시점부터 `closesAt` 직전까지 가능합니다. `closesAt` 변경은 작업 마감을 연장하지 않습니다.
- 신규 기준을 적용하는 리포트는 `cutoffAt`에 FINAL의 `opensAt`을 저장하고, 그 전에 완료되어 DONE 상태인 작업의 가중치와 배분만 집계합니다. V41 적용 전에 시작 예정 시각에 도달한 FINAL의 미생성 리포트에는 기존 `closesAt` 이하 기준을 유지합니다.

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

작업 전용 `/api/me/tasks`는 현재 스페이스와 APPROVED 팀 소속, 본인 담당 배분이 모두 유효한 `TODO/IN_PROGRESS/REVISING`만 `dueAt ASC,taskId ASC`로 반환합니다. DONE은 제외합니다. 시작일 전·기한 경과·최종 평가 시작에 따른 작업 마감·팀 삭제 동결·최소 인원 미달인 미완료 작업도 표시하고 `workRestrictionReasons`로 업무 제한을 안내합니다. 실제 완료·수정은 기존 작업 상세 API의 권한·버전·조건을 다시 검사합니다. 목록은 DTO 배열 자체이며 빈 결과는 `[]`입니다. 완료 탭·summary·상태/날짜별 필터는 제공하지 않습니다.

통합 화면은 `/api/me/todos` 응답의 `items`에서 `type`으로 작업과 동료평가를 구분하고 `(type,id)`를 항목 키로 사용합니다. `totalCount`는 페이지 크기와 관계없는 동일 조건의 전체 작업·미제출 평가 수입니다. 기존 배열 응답을 사용하는 프론트는 `response.items`와 `response.totalCount`로 변경해야 합니다. 빈 페이지에서도 `totalCount`는 실제 전체 수를 유지하며 목록과 같은 시점으로 계산합니다. 기존 `/api/me/tasks`는 작업 전용 호환 경로로 유지합니다. 평가는 최종 제출하거나 마감되면 목록에서 빠지며 임시 저장·알림 읽음은 완료로 처리하지 않습니다. 기존 평가 작성 화면으로 이동해 제출합니다. 이 조회 확장에 새 마이그레이션이나 필수 환경 변수는 없습니다.

알림 목록은 `{items,nextCursor}` 객체 자체를 반환합니다. `filter=ALL/UNREAD`, `accessibleOnly=true/false`, `size=1~100`을 지원하며 다음 페이지는 반환된 커서를 그대로 사용합니다. 헤더의 최근5개는 `filter=ALL&accessibleOnly=true&size=5`로 조회합니다. 접근 불가 기록은 전체 목록에 일반 안내/null로 가리고 안 읽음·헤더·카운트에서 제외합니다. 개별 읽음 반복은 최초 `readAt`을 유지하고, 모두 읽음 중 새로 커밋된 알림은 미읽음으로 남습니다.

업무 전이와 당시 수신자는 같은 DB 트랜잭션의 개인 알림 아웃박스에 저장합니다. 기본1초 주기의 전달 워커가 재시도하며 사건·수신자 유일성으로 중복을 방지합니다. 실패한 전달은30초 후 재시도합니다. 작업 배정·마감/배분 변경·담당 제외·완료/재수정·댓글 최초 작성·실제 평가 OPEN·최초 리포트 공개·팀 가입 승인/반려를 연결합니다. 자기 행동·동일 값 저장·댓글 수정에는 새 알림을 만들지 않습니다.

평가 마감 임박 워커는 기본30초마다 실제 OPEN·본인 미제출·남은 시간24시간 이내를 확인합니다. 마감 일정 변경마다 내부 식별자를 바꾸며 전달 직전에도 최신 일정·최종 제출·기한을 재검사합니다. 알림을 조회해서 회차가 개방/마감되거나 예약 알림이 생성되지는 않습니다. 과거 알림은 원본 데이터/권한을 복원하지 않으며 댓글·평가·산출물 원문을 복제하지 않습니다.

### 본인 담당 작업 마감 알림

현재 스페이스 소속·APPROVED 팀 소속·담당 배분이 유효한 `TODO/IN_PROGRESS/REVISING` 작업에 마감 날짜의 **3일 전·1일 전·당일 KST 00시**부터 각각 한 번 알립니다. 달력 날짜 기준이며 72/24시간 전이 아닙니다. 공동 담당자에게 각자 알리고 본인이 만든 작업도 포함합니다. DONE과 비담당 리더·관리자는 제외합니다. 마감 이후 별도 지연 알림은 보내지 않습니다.

| type | title |
| --- | --- |
| `TASK_DEADLINE_IN_THREE_DAYS` | 담당 작업의 마감이 3일 남았습니다 |
| `TASK_DEADLINE_TOMORROW` | 담당 작업의 마감이 내일입니다 |
| `TASK_DUE_TODAY` | 담당 작업의 마감이 오늘입니다 |

기존 `NotificationResponse`·목록 `{items,nextCursor}`·읽음·미읽음 수 계약을 사용합니다. `message`는 현재 작업 제목, `target`은 `{type:"TASK",id:작업 ID,taskId:null}`이며 `createdAt`은 실제 전달 시각입니다. 예약 마감일시·중복 키·아웃박스 상태는 응답에 추가하지 않습니다.

기본 30초마다 날짜별 대상을 확인하고 기존 1초 전달 워커로 처리하므로 자정 정각 수신을 보장하지 않습니다. 서버 복구나 늦은 작업 생성·배정은 해당 날짜의 단계만 보충하며 지난 날짜 단계는 소급하지 않습니다. `app.notifications.task-deadline-delay`로 확인 간격을 조정합니다. 신규 API·필수 환경 변수는 없습니다.

사용자·작업·마감일시·단계 조합당 한 번 예약합니다. 읽음·내용 수정·동일 마감의 재수정/담당 재편입은 재발송하지 않습니다. 다른 마감일시나 새 담당자는 현재 날짜에 해당하는 조합만 알립니다. 전달 전 현재 읽기 권한·APPROVED 소속·담당 배분·미완료 상태·예약 마감일시 일치·발송 날짜를 재검사합니다. 완료·삭제·담당 제외·권한 상실·일정 변경·발송 날짜 경과가 먼저 반영되면 미전달 예약은 취소합니다.

전달된 기록은 완료·재배분 후에도 현재 작업 읽기 권한이 있으면 유지합니다. 원본 삭제·권한 상실은 기존 가림과 UNREAD·미읽음 수 제외 규칙을 적용합니다. FINAL 업무 마감·팀 삭제 동결·최소 인원 미달 자체로 안내를 막지 않으며, 읽음이 작업·버전·활동·감사·브리핑 확인 상태를 변경하지 않습니다. 저장·잠금·마이그레이션은 [도메인 계약](domain.md#작업-마감-예약-알림)을 따릅니다.

V40은 개인 알림·아웃박스·공유 커서 서명 키와 평가 회차의 리마인더 일정 식별자를 추가합니다. 서명 키는 DB에 한 번 생성해 인스턴스/재시작 사이에 공유하므로 신규 필수 환경 변수는 없습니다. 배포 시 기존 Flyway 파일을 수정하지 않고 V40 적용과 Hibernate 검증을 확인합니다. 아웃박스·커서 키는 DB 백업 범위에 포함합니다. Spring 설정 `app.notifications.delivery-delay`/`app.notifications.reminder-delay`로 워커 간격을 조정할 수 있습니다. 초기 알림 자동 만료·이메일·웹 푸시는 제공하지 않습니다.

관련 계약 검증은 별도 로컬 PostgreSQL 테스트 DB에서 실행합니다. 운영/개발 원본 DB를 지정하지 않습니다.

```powershell
./gradlew.bat test --tests com.fairplay.notification.PersonalWorkspaceIntegrationTest --tests com.fairplay.report.ReportIntegrationTest bootJar
```

## 공지사항 전체 개수·문서 첨부

개발 기준은 [공지사항 도메인 계약](https://app.notion.com/p/4092567033ac81e9b645c359e2dd2078)과 연결된 API 상세입니다. `GET /api/spaces/{spaceId}/announcements`는 `{items,totalCount}`를 반환하므로 기존 배열 파싱을 `response.items`로 변경하고 전체 개수는 `response.totalCount`를 사용해야 합니다. 공지 응답에는 `attachments` 배열이 포함됩니다.

기존 JSON API로 공지를 생성한 뒤 `/api/spaces/{spaceId}/announcements/{announcementId}/attachments`에 `metadata` JSON(`expectedVersion`)과 `file` 한 개를 multipart로 업로드합니다. 관리자는 파일을 추가·삭제하고 스페이스 회원은 `/{attachmentId}/file`에서 다운로드합니다. 첨부 변경도 공지 버전을 증가시키므로 응답의 최신 버전을 다음 수정·삭제에 사용하세요.

문서 형식·파일 크기 검사는 산출물과 같고 공지당 최대10개입니다. 기존 `app.deliverables.storage-root` 비공개 원본 디렉터리와 파일 정리 워커를 공유하며, 새 필수 환경 변수는 없습니다. 공지 첨부는 팀 산출물·팀 원본 용량·AI/RAG 입력에 포함되지 않습니다.

V43은 첨부 테이블과 삭제 시 파일 정리 큐를 등록하는 트리거를 추가합니다. 배포 시 V43 적용·Hibernate validate와 기존 DB/원본 백업을 확인하세요. 첨부·공지·부모 스페이스의 참조 제거가 커밋된 뒤 원본을 정리하며, 재시도 큐는 DB 백업 범위에 포함됩니다. 공유 워커는 산출물과 공지 첨부의 현재 참조를 모두 보호합니다.

## 팀 홈 브리핑

팀 홈의 **지난 방문 이후** 카드는 생성형 AI 없이 작업·댓글·자료 변경을 규칙으로 요약합니다. 기존 Assistant API는 제거하며 기존 팀 홈 위젯과 독립적인 자료 검색 API는 유지합니다.

| API | 요청 | 응답 |
| --- | --- | --- |
| `GET /api/teams/{teamId}/briefing` | 별도 쿼리 없음 | `TeamBriefingResponse` |
| `POST /api/teams/{teamId}/briefing/acknowledge` | `{"ackToken":"조회 응답의 UUID","itemId":"task-42"}`. itemId 생략 시 전체 확인 | `204 No Content` |

현재 APPROVED 팀원만 조회·확인할 수 있습니다. MANAGER 역할만으로는 접근할 수 없으며, 관리자도 실제 팀원인 경우 팀원 권한으로 이용합니다. 인증에는 세션을, POST에는 CSRF를 사용합니다. 댓글 원문과 작성자 정보는 반환하지 않습니다.

### 조회 응답

| 필드 | 타입 | 설명 |
| --- | --- | --- |
| teamId | long | 조회한 팀 ID |
| asOf | LocalDateTime | 현재 상태·남은 시간 계산 및 확인 기준 시각 |
| hasUpdates | boolean | 표시할 미확인 변경이 있는지 |
| lastReadAt | LocalDateTime 또는 null | 사용자·팀별 마지막 확인 시각. 최초 방문은 null |
| headline | string | 전체 표시 건수의 자연어 안내. 예: 새로운 변경이 5건 있어요. 주요 소식 수는 highlights 개수로 표시 |
| totalEventCount | int | 같은 대상을 묶은 **표시 항목 수**. 원본 이벤트 개수가 아님 |
| highlights | Item[] | 중요도순 최대 2개. items에 포함된 동일 항목 |
| items | Item[] | 중요도순 전체 표시 항목. 추가 페이지 호출 없음 |
| additionalCount | int | items 중 highlights를 제외한 개수 |
| ackToken | UUID 또는 null | 조회한 공개 구간을 확인하는 서버 토큰. 표시할 변경이 없으면 null |

| Item 필드 | 타입 | 설명 |
| --- | --- | --- |
| id | string | 대상별 안정적인 식별자. 예: task-42 |
| type | string | 대표 변경 유형. 아래 규칙 참고 |
| priority | ATTENTION 또는 NORMAL | 시각적 주의 표시 |
| title | string | 현재 작업·자료의 원래 제목 |
| changeDescription | string | 제목 뒤에 이어지는 자연어 변경 설명. 예: 작업이 수정 중으로 변경됐어요. |
| description | string 또는 null | 마감 전후 시각·남은 시간·새 댓글 수 등 추가 사실. 추가 사실이 없으면 null |
| targetType | TASK 또는 DELIVERABLE | 이동할 원본 종류 |
| targetId | long | 원본 ID |
| status | TaskStatus 또는 null | 조회 시점의 작업 상태. 자료는 null |
| dueAt | LocalDateTime 또는 null | 조회 시점의 작업 마감. 자료는 null |
| occurredAt | LocalDateTime | 묶음 중 마지막 공개 이벤트의 발생 시각 |

최초 방문은 최근 7일 이내 이벤트를 보여주며, 이후에는 마지막 확인 공개 순서 다음부터 조회합니다. 같은 작업의 상태·마감·담당 배분·댓글 변경은 한 항목으로 통합하고 자료는 자료별로 묶습니다. 삭제된 작업·자료·댓글은 제외합니다. 변경이 없으면 items/highlights는 빈 배열이고 카드도 표시하지 않습니다. 모든 시각은 기존 KST LocalDateTime 계약을 따릅니다.

중요도는 다음 순서이며 같은 중요도에서는 마지막 공개 순서가 큰 항목을 우선합니다.

1. 수정 중으로 전환된 작업이 현재 24시간 이내 마감: TASK_REVISING_DUE_SOON
2. 새 지연: TASK_BECAME_OVERDUE. 완료 작업·변경된 과거 마감·확인한 지연은 제외
3. 현재 24시간 내 마감 작업의 마감 또는 담당 정보 변경
4. 마감 변경 또는 본인에게 새로 배정된 작업
5. 현재 완료 상태이고 미확인 완료 이벤트가 있는 작업
6. 일반 상태·담당 정보·댓글·자료 변경

기본 유형은 TASK_CREATED, TASK_COMPLETED, TASK_REVISING, TASK_STATUS_CHANGED, TASK_DUE_CHANGED, TASK_ASSIGNEES_CHANGED, TASK_COMMENT_CREATED, DELIVERABLE_CREATED, DELIVERABLE_UPDATED입니다. 담당 정보 변경에는 배분율 변경도 포함합니다. 실제 업무 변경과 이벤트 저장은 같은 트랜잭션이며, 작업 인계도 담당 변경으로 기록합니다. 서버가 커밋된 이벤트에 공개 순서를 부여하고 새 지연은 작업·마감 조합당 한 번 기록합니다. 기본 공개 주기는 1초이므로 변경 직후에는 짧은 반영 지연이 있을 수 있습니다.

### 확인과 오류

토큰은 사용자·팀·조회한 공개 순서 상한을 서버에서 연결하며 15분간 유효합니다. 조회 이후 새로 공개된 이벤트나 늦게 커밋된 이벤트는 확인 처리하지 않습니다. 같은 유효 토큰을 반복해 보내도 204이며, 예전 토큰을 나중에 보내도 확인 기준과 lastReadAt은 후퇴하지 않습니다. 펼침·조회는 확인 처리하지 않습니다. 원본 항목을 선택하면 `itemId`를 함께 보내 해당 대상의 조회 구간 내 변경만 확인합니다. 사용자·팀·항목별 공개 순서 상한을 별도로 저장하므로 다른 항목과 조회 이후의 같은 대상 새 변경은 미확인으로 남고, 중복·역순 요청은 상태를 후퇴시키지 않습니다. `itemId` 생략 또는 null은 기존 전체 확인 동작을 유지합니다. **N건 모두 확인했어요** 버튼은 조회 구간 전체를 확인합니다. 개별 확인은 전체 확인 기준 시각 `lastReadAt`을 갱신하지 않습니다. V40에서 개별 확인 저장 테이블을 추가하므로 백엔드를 프론트보다 먼저 배포해야 합니다. 화면은 최초 이용 시 ‘최근 7일 팀 소식’, 확인 기록이 있으면 ‘지난 확인 이후’와 마지막 확인 시각을 표시합니다. 확인 저장 실패 시 카드와 미확인 상태를 유지하고, 토큰 만료는 다시 조회하도록 안내합니다.

| 상태 | 코드 | 조건 |
| --- | --- | --- |
| 400 | INVALID_REQUEST | 양수가 아닌 팀 ID, 누락·잘못된 UUID 토큰, 조회 구간에 없는 itemId 또는 길이 오류 |
| 401 | UNAUTHORIZED | 인증되지 않음 |
| 403 | FORBIDDEN | 현재 팀원이 아니거나 타인의 토큰 사용 |
| 404 | TEAM_NOT_FOUND | 팀 없음 |
| 409 | TEAM_BRIEFING_SCOPE_MISMATCH | 다른 팀에 발급된 본인 토큰 사용 |
| 410 | TEAM_BRIEFING_EXPIRED | 유효 기간이 지났거나 존재하지 않는 토큰 |

브리핑 조회 실패는 다른 팀 홈 위젯 이용을 막지 않습니다. 프론트는 작업 상세 경로와 팀 자료의 `?deliverableId=` 직접 열기를 사용하며 자료가 삭제되면 상세 조회 오류를 안내합니다.

## 작업 일정 고정과 지연 사유

작업 상태 전환은 `TODO → IN_PROGRESS → DONE → REVISING → DONE`입니다. 같은 TODO/IN_PROGRESS/REVISING 상태 저장은 기존대로 허용하지만 `IN_PROGRESS → TODO`는 `400 INVALID_REQUEST`입니다. 진행 중·수정 중에서 시작일·마감일을 실제로 변경하면 `409 TASK_SCHEDULE_LOCKED`입니다. 완료 상태는 기존 `TASK_LOCKED` 제한을 유지하고, 수정 중으로 전환해도 일정을 바꿀 수 없습니다. 기존 값과 같은 일정 입력은 변경으로 보지 않으며 리더도 이 제한을 우회할 수 없습니다. 예상 시간·제목·설명·담당 배분의 기존 권한은 유지합니다.

`PATCH /api/tasks/{taskId}`에 선택 필드 `delayReason`을 추가합니다. 현재 담당자가 마감이 지난 IN_PROGRESS/REVISING 작업의 사유를 작성·수정할 때 사용합니다. 앞뒤 공백을 제거한 1~500자이며 공백만 입력·명시적 null·길이 초과는 `400 INVALID_REQUEST`입니다. 미지연 또는 그 외 상태에서 작성하면 `409 DELAY_REASON_NOT_ALLOWED`, 비담당 리더·관리자의 작성은 `403 FORBIDDEN`입니다. 생략하면 저장된 사유를 유지합니다. 삭제 기능은 제공하지 않습니다.

```json
{"expectedVersion": 3, "delayReason": "추가 자료 검증으로 완료가 늦어졌습니다."}
```

마감 초과는 서버 시각 `now > dueAt`로 판단하며 마감 정각에는 사유 없이 완료할 수 있습니다. 지연된 작업을 완료할 때 저장된 사유가 없으면 `409 DELAY_REASON_REQUIRED`이고 `TaskResponse.completionBlockReason`에도 `DELAY_REASON_REQUIRED`를 제공합니다. 기존 상태·담당자·최소 인원·수행 설명·산출물·팀 삭제 동결·FINAL 업무 마감 검증을 모두 유지합니다. 지연은 별도 상태가 아니며 기존 네 상태를 사용합니다.

사유와 완료를 한 요청으로 보낼 수 있습니다. 버전 검증과 사유·작성자·수정 시각·완료 상태 저장은 하나의 트랜잭션이며, 다른 완료 조건에 실패하면 사유도 저장하지 않습니다.

```json
{"expectedVersion": 3, "status": "DONE", "delayReason": "추가 자료 검증으로 완료가 늦어졌습니다."}
```

`GET /api/tasks/{taskId}`의 `TaskDetailResponse`에 `delayReason`을 추가합니다. 미작성은 null이며 작성 후에는 아래 객체입니다. 기존 TaskResponse와 목록 응답에는 사유 본문을 추가하지 않습니다.

| 필드 | 타입 | 설명 |
| --- | --- | --- |
| text | string | 저장된 지연 사유 |
| authorId | UUID 또는 null | 마지막 작성·수정자. 계정 삭제 시 null |
| authorName | string 또는 null | 현재 사용자 이름. 계정 삭제 시 null |
| updatedAt | LocalDateTime | 마지막 실제 사유 변경 시각 |

동일한 사유를 다시 저장해도 작성자·사유 수정 시각은 바뀌지 않습니다. 작업 상세를 조회할 수 있는 팀원·해당 스페이스 MANAGER에게 공개합니다. 완료 후에는 수정할 수 없고 기록을 보존합니다. DONE → REVISING 이후에는 기존 사유를 유지하며 현재 담당자가 수정하거나 기존 사유로 다시 완료할 수 있습니다. FINAL 시작 예정 시각부터 사유 입력·완료·재수정을 허용하지 않습니다.

V39는 사유와 작성자·수정 시각 컬럼을 추가합니다. 기존 데이터에 임의의 사유를 채우지 않으며 과거 완료 작업은 그대로 유지합니다. 스키마 적용 후 새 프론트의 일정 입력 잠금·사유 입력 후 완료·상세 표시를 함께 연동합니다.

## 스페이스 리포트 생성·공개

스페이스 관리자는 `POST /api/spaces/{spaceId}/reports`로 전체 팀 리포트를 생성하고, `POST /api/spaces/{spaceId}/reports/publish`로 전체를 공개합니다. 두 요청은 성공 시 `200 OK`와 스페이스 리포트 현황을 반환합니다.

최초 생성에서 두 평가 회차의 마감과 최종 제출을 확인하고 전체 팀 리포트를 한 트랜잭션으로 저장합니다. 생성 재요청은 확정 비율을 확인하고 저장된 리포트를 반환합니다. 생성 후 현황과 공개는 저장된 리포트 상태를 기준으로 처리합니다. 생성 전 공개 요청은 `409 REPORTS_NOT_GENERATED`이며, 공개가 완료되면 재요청에도 기존 공개 결과를 반환합니다.

## 리포트의 팀 내 작업량 요약

`GET /api/teams/{teamId}/report`의 `ReportResponse.workloadSummary`에서 리포트의 `cutoffAt` 기준 팀 작업량 분포를 제공합니다. 새 API 호출이나 현재 작업 목록 재집계는 필요하지 않습니다. 기존 점수 배열 `members`는 일반 팀원에게 본인 한 명만 제공하며, `workloadSummary.members`에는 고정 평가 참여자 전원의 작업량 정보만 제공합니다.

| workloadSummary 필드 | 타입 | 설명 |
| --- | --- | --- |
| equalSharePercent | number | 고정 평가 인원 N 기준 균등 비중: 100 ÷ N |
| formerMemberCompletedWorkSharePercent | number 또는 null | 고정 평가 참여자 외 탈퇴자에게 남아 있는 완료 작업량의 팀 내 비중. 재분배하지 않음 |
| members | WorkloadMember[] | 고정 평가 참여자 전원. 저장된 리포트의 순서와 이름 사용 |

| WorkloadMember 필드 | 타입 | 설명 |
| --- | --- | --- |
| userId | UUID | 고정 평가 참여자 ID |
| name | string | 리포트에 저장된 이름 |
| completedWorkSharePercent | number 또는 null | 개인 완료 작업량 ÷ 팀 전체 완료 작업량 × 100 |
| relativeToTeamAveragePercent | number 또는 null | 개인 완료 작업량 ÷ (팀 전체 완료 작업량 ÷ 고정 평가 인원) × 100. 100% 상한 없음 |

작업량은 FINAL `cutoffAt` 기준으로 저장된 완료 작업의 예상 시간에 비례하는 가중치와 담당 배분을 사용합니다. 가중치·배분을 포함한 원본 정수 단위에서 직접 계산하고 소수 넷째 자리 HALF_UP으로 반환합니다. 이미 반올림된 비중에 인원 수를 곱해 평균 대비 값을 계산하지 않습니다. 작업량 비교 지표는 반영 비율과 독립적이며 작업 반영 비율이 0%여도 팀 완료 작업량이 있으면 계산합니다. 종합점수·작업 점수의 기존 산식과 100점 상한은 바뀌지 않습니다.

예를 들어 고정 평가 인원 3명이고 비중이 61%·27%·12%이면 평균 대비 비율은 183%·81%·36%입니다. 작업 점수는 별도로 최대 100점을 유지합니다. 팀 전체 완료 작업량이 0이면 개인 비중·평균 대비·탈퇴자 비중은 모두 null입니다. 팀 전체 작업량이 양수이고 본인 완료 작업량만 0이면 두 개인 지표는 0입니다. 균등 기준은 작업 유무와 무관하게 100/N입니다.

탈퇴자의 기존 완료 작업량을 팀 합계에 포함하는 현재 리포트 정책을 유지합니다. `formerMemberCompletedWorkSharePercent`가 양수이면 고정 평가 참여자 비중의 합계는 100% 미만일 수 있습니다. 이 몫을 다른 팀원에게 나눠 주거나 참여자 비중을 100%로 재보정하지 않습니다. 각 비중을 독립적으로 반올림하므로 표시 합계에 소수점 오차가 있을 수 있습니다.

기준 시각은 기존 응답의 `cutoffAt`입니다. 현재 작업 수정·삭제, 현재 사용자 이름 변경과 무관하게 저장된 리포트만 사용하며 조회로 리포트를 수정하지 않습니다. 기존 리포트의 저장 데이터로 산출하므로 DB 마이그레이션·리포트 재생성은 필요하지 않습니다.

권한은 기존 조회 계약을 따릅니다. 일반 팀원은 공개 후 자신의 팀 리포트에서 조회하고 관리자는 해당 스페이스의 미공개 리포트도 조회합니다. 일반 팀원에게 추가로 공개하는 범위는 팀원별 ID·이름·작업량 비중·해당 작업량의 평균 대비 값입니다. 타인의 종합점수·동료 평가 점수·사유 원문은 이 요약에 포함하지 않습니다. 미생성·미공개 일반 조회의 null, 비소속·다른 스페이스의 403, 미인증 401 계약은 유지합니다.

### 화면 연동

| 화면 표시 | 사용할 응답 값 |
| --- | --- |
| 내 완료 작업량 비중 | `workloadSummary.members`에서 본인 `userId`의 `completedWorkSharePercent` |
| 팀 평균 대비 내 완료 작업량 | 같은 항목의 `relativeToTeamAveragePercent` |
| 팀원별 완료 작업량 비중 | `workloadSummary.members` 전체 |
| 균등 기준선 | `workloadSummary.equalSharePercent` |
| 기준 시각 | 리포트의 `cutoffAt` |

개인 화면은 본인 `userId`로, 관리자 화면은 선택한 팀원의 `userId`로 작업량 요약 항목을 찾습니다. 일반 팀원에게 본인 점수만 제공하는 기존 `report.members` 배열로 팀 분포를 그리지 않습니다.

평균 대비 값은 서버가 반환한 `relativeToTeamAveragePercent`를 그대로 사용하고 `completedWorkSharePercent × evaluatedMemberCount`로 다시 계산하지 않습니다. 동일 작업량인 3명은 비중이 33.3333%여도 평균 대비 값은 정확히 100.0000%입니다. 평균 비교의 인원과 균등 기준은 현재 팀원 수로 대체하지 않습니다.

작업량이 0인 팀의 null은 ‘산정 대상 없음’ 등으로 표시하고 0%로 바꾸지 않습니다. 팀 작업량은 있지만 본인 완료 작업량이 없는 경우의 0%는 유효한 값입니다. `formerMemberCompletedWorkSharePercent > 0`이면 ‘탈퇴한 팀원 몫’을 별도로 표시하며 탈퇴자별 이름·ID를 추정하지 않습니다.

이름과 수치는 저장된 리포트 응답을 사용하고 현재 팀·작업 API로 대체하지 않습니다. 실제 API 응답을 화면에 연결하며, API 실패나 요약 누락을 예시 데이터로 대체하지 않습니다. 미생성·비공개·권한 처리는 기존 리포트 조회 계약을 따릅니다.

### 응답 예시

아래는 설명용 응답 일부이며 실제 사용자 데이터가 아닙니다. 소수 넷째 자리까지 반환합니다.

```json
{
  "cutoffAt": "2026-11-10T18:00:00",
  "evaluatedMemberCount": 3,
  "workloadSummary": {
    "equalSharePercent": 33.3333,
    "formerMemberCompletedWorkSharePercent": 0.0000,
    "members": [
      {
        "userId": "00000000-0000-0000-0000-000000000001",
        "name": "팀원 A",
        "completedWorkSharePercent": 61.0000,
        "relativeToTeamAveragePercent": 183.0000
      },
      {
        "userId": "00000000-0000-0000-0000-000000000002",
        "name": "팀원 B",
        "completedWorkSharePercent": 27.0000,
        "relativeToTeamAveragePercent": 81.0000
      },
      {
        "userId": "00000000-0000-0000-0000-000000000003",
        "name": "팀원 C",
        "completedWorkSharePercent": 12.0000,
        "relativeToTeamAveragePercent": 36.0000
      }
    ]
  }
}
```

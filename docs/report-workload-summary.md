# 팀 내 작업량 요약 — 프론트 연동 계약

개인 리포트 화면의 세 지표를 기존 `GET /api/teams/{teamId}/report` 응답에서 제공합니다. 기준은 조회 시각이 아닌 `report.cutoffAt`이며, 모든 수치는 해당 FINAL 마감 기준으로 생성·저장된 리포트에서 계산합니다.

## 사용할 필드

- 내 완료 작업량 비중: `report.workloadSummary.members`에서 본인 userId를 찾아 `completedWorkSharePercent` 사용
- 팀 평균 대비 내 완료 작업량: 같은 항목의 `relativeToTeamAveragePercent` 사용. 100%를 초과할 수 있으며 제한하거나 작업 점수로 대체하지 않음
- 팀원별 완료 작업량 비중: `report.workloadSummary.members` 전체 사용
- 균등 기준선: `report.workloadSummary.equalSharePercent` 사용
- 기준 시각: `report.cutoffAt` 사용

`report.members`는 기존 점수·동료 평가 결과 배열이며 일반 팀원에게는 본인 한 명만 포함합니다. 팀 분포를 이 배열로 그리지 않습니다. 관리자는 선택한 팀원의 userId로 요약 항목을 찾으면 됩니다.

## 예시 응답 부분

아래 값은 설명용 예시입니다. 저장된 원본 단위에서 계산하고 소수 넷째 자리까지 반환합니다.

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

## 화면 반영

1. 현재 미리보기에서만 렌더링하는 조건을 제거하고, 운영 리포트 응답의 `workloadSummary`를 연결합니다. 이 백엔드 작업에서는 프론트 코드를 변경하지 않습니다.
2. 예시 화면의 `completedWorkSharePercent × evaluatedMemberCount` 계산은 서버의 `relativeToTeamAveragePercent`로 교체합니다. 동일 작업량 3명은 비중이 33.3333%여도 평균 대비 값은 정확히 100.0000%입니다.
3. 평균 비교의 인원은 현재 팀원 수가 아닌 리포트의 고정 평가 인원입니다. 균등 기준도 서버 값으로 표시합니다.
4. 작업량이 0인 팀은 비중·평균 비교가 null입니다. ‘산정 대상 없음’ 등으로 표시하고 0%로 바꾸지 않습니다. 팀 작업량은 있지만 본인 완료가 없는 경우의 0%는 유효한 값입니다.
5. `formerMemberCompletedWorkSharePercent > 0`이면 ‘탈퇴한 팀원 몫’ 등 별도 행·설명으로 구분합니다. 고정 평가 참여자의 비중을 100%로 재조정하지 않습니다. 탈퇴자별 이름·ID를 제공하는 필드는 아닙니다.
6. 이름과 수치는 리포트에 저장된 값이며 현재 팀·작업 API로 대체하지 않습니다. 팀원별 표시에는 동료 평가 점수나 종합점수를 함께 노출하지 않습니다.
7. API 실패나 요약 누락을 예시 데이터로 대체하지 않습니다. 리포트 전체의 미생성·비공개·권한 처리는 기존 화면 계약을 유지합니다.

새 필수 환경 변수나 DB 마이그레이션은 없습니다. 백엔드 API 배포와 프론트의 위 연동을 완료해야 실제 서비스 화면에 표시됩니다. 이 구현은 운영 서버 배포를 포함하지 않습니다.

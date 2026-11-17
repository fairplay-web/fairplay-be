ALTER TABLE evaluation_rounds
    ADD COLUMN legacy_report_cutoff boolean NOT NULL DEFAULT false;

-- 회차 일정과 업무 시계는 서울 현지 시각을 사용한다.
UPDATE evaluation_rounds
SET legacy_report_cutoff = true
WHERE type = 'FINAL'
  AND opens_at <= (statement_timestamp() AT TIME ZONE 'Asia/Seoul');

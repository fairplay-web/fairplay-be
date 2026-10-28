-- 개발 데이터는 새 산식으로 다시 생성한다. 원본 작업·산출물·동료 평가는 유지한다.
DELETE FROM personal_notification_outbox WHERE type = 'CONTRIBUTION_REPORT_PUBLISHED';
DELETE FROM personal_notifications WHERE type = 'CONTRIBUTION_REPORT_PUBLISHED';
DELETE FROM contribution_reports;
UPDATE spaces SET report_weights = NULL, version = version + 1 WHERE report_weights IS NOT NULL;

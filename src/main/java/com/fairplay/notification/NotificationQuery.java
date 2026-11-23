package com.fairplay.notification;

/** The same current-access projection is used before pagination, counting and bulk read selection. */
final class NotificationQuery {
    private NotificationQuery() { }

    static String projection(String table) {
        return """
                SELECT notification.*,
                    space_member.id IS NOT NULL AND CASE
                        WHEN notification.type IN ('TASK_ASSIGNED','TASK_UPDATED','TASK_UNASSIGNED','TASK_COMPLETED','TASK_REVISING',
                            'TASK_DEADLINE_IN_THREE_DAYS','TASK_DEADLINE_TOMORROW','TASK_DUE_TODAY')
                            THEN task.id=notification.target_id AND team.space_id=notification.space_id
                                AND (team_member.id IS NOT NULL OR space_member.role='MANAGER')
                        WHEN notification.type='TASK_COMMENT_CREATED'
                            THEN comment.id IS NOT NULL AND task.id=comment.task_id
                                AND team.space_id=notification.space_id AND team_member.id IS NOT NULL
                        WHEN notification.type IN ('EVALUATION_ROUND_OPENED','EVALUATION_DEADLINE_APPROACHING')
                            THEN evaluation_round.space_id=notification.space_id AND participant.id IS NOT NULL
                        WHEN notification.type='CONTRIBUTION_REPORT_PUBLISHED'
                            THEN report.team_id=team.id AND report.status='PUBLISHED'
                                AND team.space_id=notification.space_id
                                AND (team_member.id IS NOT NULL OR space_member.role='MANAGER')
                        WHEN notification.type IN ('TEAM_APPLICATION_APPROVED','TEAM_APPLICATION_REJECTED')
                            THEN application.team_id=team.id AND application.user_id=notification.recipient_id
                                AND team.space_id=notification.space_id
                        ELSE false END AS accessible,
                    CASE
                        WHEN notification.type IN ('TASK_ASSIGNED','TASK_UPDATED','TASK_UNASSIGNED','TASK_COMPLETED','TASK_REVISING','TASK_COMMENT_CREATED',
                            'TASK_DEADLINE_IN_THREE_DAYS','TASK_DEADLINE_TOMORROW','TASK_DUE_TODAY')
                            THEN task.title
                        WHEN notification.type IN ('EVALUATION_ROUND_OPENED','EVALUATION_DEADLINE_APPROACHING')
                            THEN CASE WHEN evaluation_round.type='MID' THEN '중간 동료 평가' ELSE '최종 동료 평가' END
                        ELSE team.name END AS message
                FROM %s notification
                LEFT JOIN teams team ON team.id=notification.team_id
                LEFT JOIN space_memberships space_member ON space_member.space_id=notification.space_id
                    AND space_member.user_id=notification.recipient_id
                LEFT JOIN team_memberships team_member ON team_member.team_id=notification.team_id
                    AND team_member.user_id=notification.recipient_id AND team_member.status='APPROVED'
                LEFT JOIN task_comments comment ON notification.type='TASK_COMMENT_CREATED'
                    AND comment.id=notification.target_id AND comment.task_id=notification.task_id
                LEFT JOIN tasks task ON task.id=notification.task_id AND task.team_id=notification.team_id
                LEFT JOIN evaluation_rounds evaluation_round ON notification.type IN
                    ('EVALUATION_ROUND_OPENED','EVALUATION_DEADLINE_APPROACHING')
                    AND evaluation_round.id=notification.target_id
                LEFT JOIN evaluation_round_participants participant ON participant.round_id=evaluation_round.id
                    AND participant.user_id=notification.recipient_id AND participant.team_id=notification.team_id
                LEFT JOIN contribution_reports report ON notification.type='CONTRIBUTION_REPORT_PUBLISHED'
                    AND report.id=notification.target_id
                LEFT JOIN team_memberships application ON notification.type IN
                    ('TEAM_APPLICATION_APPROVED','TEAM_APPLICATION_REJECTED') AND application.id=notification.target_id
                """.formatted(table);
    }
}

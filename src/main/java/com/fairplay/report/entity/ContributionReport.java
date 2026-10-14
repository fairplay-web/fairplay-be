package com.fairplay.report.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import lombok.Getter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Getter
@Entity
@Table(name = "contribution_reports")
public class ContributionReport {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "team_id", nullable = false, updatable = false, unique = true)
    private Long teamId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private ReportStatus status;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "snapshot_json", nullable = false, updatable = false, columnDefinition = "jsonb")
    private ReportSnapshot snapshot;
    @Column(nullable = false, updatable = false)
    private OffsetDateTime createdAt;
    private OffsetDateTime publishedAt;

    protected ContributionReport() { }

    public ContributionReport(Long teamId, ReportSnapshot snapshot, OffsetDateTime createdAt) {
        this.teamId = teamId;
        this.snapshot = snapshot;
        this.status = ReportStatus.UNPUBLISHED;
        this.createdAt = createdAt;
    }

    public void publish(OffsetDateTime publishedAt) {
        if (status == ReportStatus.PUBLISHED) return;
        this.status = ReportStatus.PUBLISHED;
        this.publishedAt = publishedAt;
    }
}

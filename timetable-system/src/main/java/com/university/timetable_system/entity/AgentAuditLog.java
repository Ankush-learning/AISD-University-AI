package com.university.timetable_system.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "agent_audit_logs")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class AgentAuditLog {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "run_id", nullable = false, unique = true, length = 40)
    private String runId;

    @Column(name = "workflow_type", nullable = false, length = 40)
    private String workflowType;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String prompt;

    @Column(name = "actor_email", nullable = false, length = 150)
    private String actorEmail;

    @Column(name = "actor_role", nullable = false, length = 30)
    private String actorRole;

    @Column(name = "timetable_id")
    private Long timetableId;

    @Column(name = "department_id")
    private Long departmentId;

    @Column(name = "execution_mode", nullable = false, length = 30)
    @Builder.Default
    private String executionMode = "fallback_keyword";

    @Column(nullable = false, length = 40)
    private String status;

    @Column(name = "clarification_question", columnDefinition = "TEXT")
    private String clarificationQuestion;

    @Column(name = "clarification_options", columnDefinition = "TEXT")
    private String clarificationOptions;

    @Column(name = "proposed_action_type", length = 40)
    private String proposedActionType;

    @Column(name = "proposed_action_payload", columnDefinition = "TEXT")
    private String proposedActionPayload;

    @Column(name = "proposed_entries_json", columnDefinition = "TEXT")
    private String proposedEntriesJson;

    @Column(name = "impact_summary", columnDefinition = "TEXT")
    private String impactSummary;

    @Column(name = "final_summary", columnDefinition = "TEXT")
    private String finalSummary;

    @Column(name = "total_duration_ms", nullable = false)
    @Builder.Default
    private Double totalDurationMs = 0.0;

    @Column(name = "human_decision", length = 30)
    private String humanDecision;

    @Column(name = "decided_by_email", length = 150)
    private String decidedByEmail;

    @Column(name = "decision_notes", columnDefinition = "TEXT")
    private String decisionNotes;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "decided_at")
    private LocalDateTime decidedAt;
}

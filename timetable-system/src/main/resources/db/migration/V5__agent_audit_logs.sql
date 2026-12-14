-- ============================================================================
-- V5__agent_audit_logs.sql
-- Immutable Audit Log & Human-in-the-Loop (HITL) State for LangGraph AI Agents
-- ============================================================================

CREATE TABLE agent_audit_logs (
    id BIGSERIAL PRIMARY KEY,
    run_id VARCHAR(40) NOT NULL UNIQUE,
    workflow_type VARCHAR(40) NOT NULL,
    prompt TEXT NOT NULL,
    actor_email VARCHAR(150) NOT NULL,
    actor_role VARCHAR(30) NOT NULL,
    timetable_id BIGINT REFERENCES timetables(id) ON DELETE SET NULL,
    status VARCHAR(40) NOT NULL,
    proposed_action_type VARCHAR(40),
    proposed_action_payload TEXT,
    impact_summary TEXT,
    final_summary TEXT,
    total_duration_ms DOUBLE PRECISION NOT NULL DEFAULT 0,
    human_decision VARCHAR(30),
    decided_by_email VARCHAR(150),
    decision_notes TEXT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    decided_at TIMESTAMP,
    CONSTRAINT chk_agent_status CHECK (
        status IN ('COMPLETED', 'AWAITING_HUMAN_APPROVAL', 'EXECUTED', 'REJECTED_BY_HUMAN', 'BLOCKED_BY_GUARDRAIL', 'FAILED')
    )
);

CREATE INDEX idx_agent_audit_created ON agent_audit_logs(created_at DESC);
CREATE INDEX idx_agent_audit_status ON agent_audit_logs(status);

-- ============================================================================
-- V6__agent_preview_snapshots_and_statuses.sql
-- Expand agent_audit_logs allowed statuses and persist preview snapshots,
-- clarification details, department ownership, and execution mode.
-- ============================================================================

ALTER TABLE agent_audit_logs
    DROP CONSTRAINT IF EXISTS chk_agent_status;

ALTER TABLE agent_audit_logs
    ADD CONSTRAINT chk_agent_status CHECK (
        status IN (
            'COMPLETED',
            'AWAITING_HUMAN_APPROVAL',
            'EXECUTED',
            'REJECTED_BY_HUMAN',
            'REJECTED_STALE',
            'NEEDS_CLARIFICATION',
            'STEP_LIMIT_REACHED',
            'BLOCKED_BY_GUARDRAIL',
            'FAILED'
        )
    );

ALTER TABLE agent_audit_logs
    ADD COLUMN IF NOT EXISTS department_id BIGINT REFERENCES departments(id) ON DELETE SET NULL,
    ADD COLUMN IF NOT EXISTS execution_mode VARCHAR(30) NOT NULL DEFAULT 'fallback_keyword',
    ADD COLUMN IF NOT EXISTS clarification_question TEXT,
    ADD COLUMN IF NOT EXISTS clarification_options TEXT,
    ADD COLUMN IF NOT EXISTS proposed_entries_json TEXT;

CREATE INDEX IF NOT EXISTS idx_agent_audit_dept ON agent_audit_logs(department_id);

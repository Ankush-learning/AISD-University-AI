# Agentic AI Architecture & Safety Guardrails — UniSchedule AI

## 1. Identified Automation Opportunities
University timetable administration involves multi-step operational workflows across faculty rosters, room capacities, lab equipment, constraint solving, conflict checks, and cross-department schedules:

| Workflow | Multi-Step Operational Process | Agentic Workflow Behavior |
|---|---|---|
| **Disruption Recovery** | Identify all classes affected by faculty leave or room outage → filter to qualified substitutes or eligible rooms → check current timetable, `max_weekly_hours`, and other `PUBLISHED` timetables in the same semester → avoid clashes between replacements → validate → apply atomically | Plans coordinated batch recovery across every affected class in dry-run mode, lists any unresolved classes with reasons, verifies zero conflicts, and pauses for human approval before applying all replacements in one transaction to the **recurring weekly timetable**. |
| **Schedule Optimization & Infeasibility Triage** | Gather offerings, elective groups, rooms, faculty availability, and bookings in other published timetables → run OR-Tools CP-SAT → diagnose bottlenecks if infeasible or verify hard constraints if feasible → persist exact schedule | Runs CP-SAT in dry-run mode, diagnoses infeasibility bottlenecks with concrete relaxation suggestions, or stores the exact verified preview entries for human approval (saved without re-running the solver). |
| **Utilization & Conflict Auditing** | Audit all occupied slots for hard-constraint and cross-timetable conflicts → evaluate room usage, faculty load against `max_weekly_hours`, and preference satisfaction | Runs read-only validation and utilization analytics and returns a structured summary without requesting any database mutation. |
| **Pre-Publish Verification** | Verify live schedule has zero internal and cross-semester published conflicts → verify `ADMIN` permission → publish | Audits the live timetable in read-only mode, enforces `ADMIN`-only role gating in code, and pauses at the human approval checkpoint before publishing. |

---

## 2. LangGraph Cyclic Tool-Calling Architecture

The agent layer is implemented with **LangGraph `StateGraph` (`langgraph==0.2.60`)** in `scheduler-engine/app/agent_graph.py`, paired with strict read-only/dry-run tools in `scheduler-engine/app/agent_tools.py`, a provider-agnostic HTTP LLM client in `scheduler-engine/app/llm_client.py`, Spring Boot orchestration in `AgentService.java` / `AgentController.java`, PostgreSQL audit and preview snapshot storage (`V5__agent_audit_logs.sql` and `V6__agent_preview_snapshots_and_statuses.sql`), and the React UI in `AgentCopilotPage.jsx`.

### Configuration & Execution Modes
- **Environment variables** (placeholders in `scheduler-engine/.env.example`; never commit secrets or keys):
  - `LLM_PROVIDER`: `openai`, `gemini`, `anthropic`, or `openai_compatible`
  - `LLM_MODEL`: provider model name (defaults to `gpt-4o-mini`, `gemini-3.5-flash-lite`, or `claude-3-5-haiku-latest`)
  - `LLM_API_KEY`: provider API key
  - `LLM_BASE_URL` *(optional)*: custom base URL for `openai_compatible` endpoints
  - `LLM_TIMEOUT_SECONDS`: HTTP request timeout enforced via `httpx.Client` (default `25` seconds)
- **Two explicit execution modes** (always recorded in `execution_mode`, `steps`, and `agent_audit_logs.execution_mode`):
  1. `llm_tool_calling`: When `LLM_API_KEY` is configured (or an offline fake client is injected in tests), `llm_agent` reads the request, selects a tool, inspects the tool output, and chooses the next step in a cycle until finished or **8 tool steps** (`MAX_AGENT_STEPS = 8`, enforced in Python code).
  2. `fallback_keyword`: When `LLM_API_KEY` is unset, `LLM_PROVIDER` is unsupported, or any LLM API call fails/times out, the graph automatically routes to the deterministic keyword router (`fallback_planner` → `fallback_executor`) and records the exact `fallback_reason` in both the execution trace and API response.

```mermaid
flowchart TD
    User["Admin / HOD Request\n(AgentCopilotPage.jsx)"] --> SB["Spring Boot AgentController & AgentService\n(JWT + RBAC + DepartmentAccessGuard;\nno open DB TX during engine HTTP call)"]
    SB --> G1["Node 1: input_guardrail\n(GR-01 Injection Filter + GR-02 RBAC)"]
    G1 -->|Blocked| END_BLK(["BLOCKED_BY_GUARDRAIL"])

    G1 -->|LLM Configured| LLM["Node 2: llm_agent\n(Reads request & tool outputs;\nchooses next tool or final answer)"]
    G1 -->|No Key| FBP["fallback_planner\n(Keyword Router + No-Guessing Check)"]

    LLM -->|Tool Call & steps < 8| TOOL["Node 3: tool_executor\n(Pydantic Validation, extra=forbid,\nRead-Only & Dry-Run Tools Only)"]
    TOOL -->|Continue & steps < 8| LLM
    TOOL -->|Clarification / Proposal / 8-Step Cap| VER["Node 4: verifier_guardrail\n(GR-03 Step Budget + GR-04 0-Conflict + GR-05 Role & HITL Gate)"]
    LLM -->|Final Answer or 8-Step Cap| VER
    LLM -->|LLM Error / Timeout| FBP

    FBP -->|Missing or Ambiguous Target| VER
    FBP -->|Resolved| FBE["fallback_executor\n(Deterministic Dry-Run Tools)"]
    FBE --> VER

    VER -->|Missing / Ambiguous Input| CLAR(["NEEDS_CLARIFICATION\nQuestion + Options"])
    VER -->|8-Step Cap Reached| CAP(["STEP_LIMIT_REACHED\nMutation Withheld"])
    VER -->|Read-Only Task| DONE(["COMPLETED"])
    VER -->|Verified Proposal via dry_run_id| HITL{"Human-in-the-Loop Checkpoint\nAWAITING_HUMAN_APPROVAL\n(Preview Entries Stored in PostgreSQL)"}

    HITL -->|Approve| REVAL["Spring Boot approveRun\n(Re-validate exact preview against live DB\n+ other PUBLISHED timetables in same semester;\nnever re-runs solver)"]
    REVAL -->|Valid| COMMIT["Atomic @Transactional Commit\n(Exact Preview Entries or Batch Recovery)\nStatus: EXECUTED"]
    REVAL -->|Stale / Conflicting Now| STALE(["REJECTED_STALE (HTTP 409)\nZero Timetable Changes"])
    HITL -->|Reject| REJ(["REJECTED_BY_HUMAN\nZero DB Changes"])

    COMMIT --> AUDIT[("PostgreSQL agent_audit_logs\n(V5 + V6 Audit & Snapshot Log)")]
    STALE --> AUDIT
    REJ --> AUDIT
    CLAR --> AUDIT
    CAP --> AUDIT
    DONE --> AUDIT
    END_BLK --> AUDIT
```

---

## 3. Integrated Tool Registry (`scheduler-engine/app/agent_tools.py`)

Every tool exposed to the LLM is either **read-only** or **dry-run only** and validates arguments against a strict Pydantic `BaseModel` configured with `ConfigDict(extra="forbid")`. The model has no database write tools, no approval tools, and no ability to set or change user roles.

| Tool Name | Mode | Validated Arguments | Behavior |
|---|---|---|---|
| `inspect_academic_state` | Read-Only | `{}` | Summarizes department, semester, offerings, elective groups, faculty roster (IDs/names/`max_weekly_hours`), room roster (IDs/numbers/capacities/availability), live entries count, and count of bookings in other published timetables in the same semester. |
| `lookup_entities` | Read-Only | `query`, `entity_type` (`faculty` \| `room` \| `all`) | Searches faculty and rooms to check whether a referenced target exists, is missing, or is ambiguous. |
| `run_cpsat_optimizer_dry_run` | Dry-Run | `{}` | Runs Google OR-Tools CP-SAT (enforcing hard constraints including `max_weekly_hours` and external published semester bookings) plus independent validation. If feasible with 0 conflicts, stores exact entries server-side under a `dry_run_id` (`DR-OPT-*`). |
| `diagnose_infeasibility` | Read-Only | `dry_run_id` *(optional)* | Reports infeasibility root causes (capacity, `max_weekly_hours`, lab equipment, availability windows) and concrete relaxation suggestions. |
| `plan_disruption_recovery_dry_run` | Dry-Run | `disruption_type`, `affected_faculty_id`, `affected_room_id`, `affected_day_of_week` (`1..6`), `all_week`, `reason` | Enforces valid faculty/room IDs and explicit weekday or `all_week=true` in code. Computes qualified-only, clash-free batch replacements across every affected class (checking both current and other `PUBLISHED` timetables in the same semester), lists unresolved classes, validates 0 conflicts, and stores the verified plan server-side under a `dry_run_id` (`DR-REC-*`). |
| `validate_live_schedule` | Read-Only | `{}` | Independently audits all hard constraints across every occupied slot (including `max_weekly_hours` and other published timetables in the same semester); registers a `DR-PUB-*` dry-run artifact when a live timetable is conflict-free. |
| `generate_utilization_report` | Read-Only | `{}` | Computes active room utilization, seat-fill efficiency, preference satisfaction, overloaded faculty, and underutilized rooms. |
| `ask_clarification` | Terminal Read-Only | `question`, `options` | Stops the loop cleanly with `status = "NEEDS_CLARIFICATION"` whenever a teacher, room, or day is missing, unknown, relative (`today`/`tomorrow`), or ambiguous. |
| `propose_action` | Terminal HITL Gate | **`dry_run_id` only** (`extra="forbid"`) | Looks up `dry_run_id` in this run's server-side `dry_run_store`. The server builds the complete `ProposedAction` payload and `preview_entries`; the model never writes entries, IDs, slots, or payloads. Unknown IDs or extra fields are rejected in code. |

---

## 4. Safety, Guardrails & Transactional Guarantees

### Python Engine Guardrails (`agent_graph.py`)
1. **`GR-01` Prompt Injection & Policy Bypass Filter**: Blocks attempts to override guardrails, skip conflict validation, or bypass approval gates before planning or LLM invocation.
2. **`GR-02` Role-Based Access Control (RBAC)**: Enforced in Spring Security (`@PreAuthorize("hasAnyRole('ADMIN', 'HOD')")`) and again in `input_guardrail` using the server-verified JWT user role.
3. **`GR-03` Execution Step Budget (`MAX_AGENT_STEPS = 8`)**: Enforced in code on `tool_executor` and `llm_agent`. Reaching 8 tool steps without finishing halts execution with `status = "STEP_LIMIT_REACHED"` and withholds any mutation proposal.
4. **`GR-04` Zero-Conflict Hard Invariant**: Independent validation checks every occupied slot across faculty, room, section, parallel elective groups, breaks, room type/capacity/features, `max_weekly_hours`, and bookings in other `PUBLISHED` timetables for the same semester. Any proposal with conflicts is discarded.
5. **`GR-05` Action Privilege & Mandatory HITL Gate**: All state-changing actions (`APPLY_REALLOCATION`, `GENERATE_TIMETABLE`, `PUBLISH_TIMETABLE`) require explicit human approval. `PUBLISH_TIMETABLE` is additionally restricted to `ADMIN` in both Python (`GR-05`) and Java (`AgentService.approveRun`).
6. **No Guessing**: Missing, unknown, relative (`today`/`tomorrow`), or ambiguous teachers, rooms, or weekdays return `NEEDS_CLARIFICATION` with a question and candidate options; the agent never defaults to the first timetable entry.

### Spring Boot & PostgreSQL Guarantees (`AgentService.java`, `TimetableService.java`, `ReallocationService.java`, `DepartmentAccessGuard.java`)
1. **Service-to-Service Authentication (`X-Internal-Token`) & Fail-Closed Defaults**: All Python FastAPI `/api/v1/*` routes enforce `SCHEDULER_INTERNAL_TOKEN` via constant-time `X-Internal-Token` comparison (failing closed with `503` if unconfigured and `401` if invalid), `RestTemplate` in `AppConfig.java` attaches `X-Internal-Token` on every request, and `AgentExecuteRequest.actor_role` defaults to `"UNAUTHORIZED"`.
2. **Department-Scoped HOD Access**: `DepartmentAccessGuard` enforces that `HOD` users may only run, approve, or reject agent actions — and call normal `generate`, `regenerate`, `review`, `reallocate/recommend`, and `reallocate/apply` endpoints — for their own department (returning HTTP `403 Forbidden` across departments).
3. **No Database Transaction Held During External HTTP Calls**: `AgentService.execute`, `ReallocationService.recommend`, and `TimetableService.generate`/`regenerate` load read-only context first, perform HTTP calls to the Python engine / LLM outside any DB transaction (with explicit connect/read timeouts on `RestTemplate` and `httpx.Client`), and open short write transactions only when persisting results.
4. **Full Hard-Invariant Independent Validation & Ownership Checks**: `TimetableConflictValidator.java` verifies overlaps (intra-timetable + other `PUBLISHED` semester timetables), `max_weekly_hours`, faculty availability, substitute qualifications, room availability/type/features/capacity, multi-slot duration/continuity, session counts, and parallel elective group synchronization (`ELECTIVE_SYNC_VIOLATION`). `ReallocationService` rejects cross-timetable entry IDs before mutation and aborts cleanly if moving an elective breaks group synchronization.
5. **Approve What Was Previewed + Stale Rejection**:
   - Previewed timetable entries (`proposed_entries_json`) and batch replacement snapshots (`expectedFacultyId`, `expectedRoomId`, `expectedStartSlotId`, `expectedOccupiedSlotIds`) are saved with the audit record (`V6__agent_preview_snapshots_and_statuses.sql`).
   - On approval, Java re-validates the exact stored preview against current live PostgreSQL data using the same university-wide faculty set as preview, including live faculty availability, course qualifications, room availability/features/capacity, `max_weekly_hours`, and bookings in other `PUBLISHED` timetables in the same semester — **without calling the solver again** — and enforces a configurable proposal TTL (`app.agent.approval-ttl-minutes`, default 24 hours).
   - If the preview is expired, invalid, or stale, the run is recorded as `REJECTED_STALE`, zero timetable rows are modified, and HTTP `409 Conflict` is returned with the exact reasons.
6. **Atomic Batch Leave Recovery**: All planned replacements for a leave or room outage are applied inside one `@Transactional` method (`ReallocationService.applyBatch`), clearing old `entry_slots` across the batch before inserting replacements and re-validating zero conflicts before commit. The approval card explicitly informs the reviewer that leave recovery updates the **recurring weekly timetable** (not a dated override).
7. **Authentication & Account Security**: Public registration (`POST /api/auth/register`) creates `STUDENT` accounts only; `JwtService` fails fast at startup if `JWT_SECRET` is missing or shorter than 32 bytes; `application.yaml` has no hardcoded PostgreSQL password or JWT secret fallbacks; faculty availability and preference edits are restricted to the owning faculty member or `ADMIN`.

---

## 5. Leave Recovery Timing Evaluation (To Be Measured)

Use the table below to record your own measured timings comparing manual leave recovery against the Agentic AI workflow for a single faculty leave recovery scenario:

| Trial / Scenario | Affected Classes Count | Manual Time (mm:ss) | Agent Time — Run + Human Review & Approval (mm:ss) | Agent Mode (`llm_tool_calling` / `fallback_keyword`) | Conflicts After Recovery | Notes / Unresolved Classes |
|---|---|---|---|---|---|---|
| Trial 1 | | | | | | |
| Trial 2 | | | | | | |
| Trial 3 | | | | | | |
| **Average** | | | | | | |

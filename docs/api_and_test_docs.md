# API Documentation & Test Case Specification

## 1. Spring Boot REST API Endpoints (`http://localhost:8080`)

### Authentication
| Method | Endpoint | Roles | Description |
|---|---|---|---|
| `POST` | `/api/auth/register` | Public | Register a new `STUDENT` account (privileged roles rejected with `403`) and return JWT |
| `POST` | `/api/auth/login` | Public | Authenticate user and return JWT + role/department/faculty/section IDs |

### Academic Structure & Elective Groups
| Method | Endpoint | Roles | Description |
|---|---|---|---|
| `GET/POST/PUT/DELETE` | `/api/departments` | Auth / `ADMIN` | Manage academic departments |
| `GET/POST/DELETE` | `/api/programs` | Auth / `ADMIN` | Manage degree programs |
| `GET/POST` | `/api/semesters`, `/api/academic-years` | Auth / `ADMIN` | Manage academic years & semesters |
| `GET/POST/DELETE` | `/api/sections` | Auth / `ADMIN` | Manage sections and student strengths |
| `GET/POST/DELETE` | `/api/courses` | Auth / `ADMIN` | Manage core and elective courses |
| `GET/POST/DELETE` | `/api/course-offerings` | Auth / `ADMIN` | Assign course + section + faculty + session type + required features |
| `GET/POST` | `/api/elective-groups` | Auth / `ADMIN` | Configure parallel / non-overlapping student elective groups |

### Faculty & Resources
| Method | Endpoint | Roles | Description |
|---|---|---|---|
| `GET/POST/DELETE` | `/api/faculty` | Auth / `ADMIN` | Manage faculty profiles and workload caps |
| `GET/PUT` | `/api/faculty/{id}/availability` | `ADMIN`, owning `FACULTY` | View/update unavailable time slots (restricted to owning faculty or `ADMIN`) |
| `GET/PUT` | `/api/faculty/{id}/preferences` | `ADMIN`, owning `FACULTY` | View/update preferred/avoided teaching hours (restricted to owning faculty or `ADMIN`) |
| `GET/POST/DELETE` | `/api/rooms`, `/api/room-features` | Auth / `ADMIN` | Manage classrooms, laboratories, capacities & equipment |
| `GET/POST/DELETE` | `/api/time-slots` | Auth / `ADMIN` | Manage Mon–Sat teaching & break time slots |
| `GET/PUT` | `/api/constraints` | Auth / `ADMIN` | Configure hard/soft constraint weights |
| `GET/PATCH` | `/api/notifications` | Auth | Read Observer-generated timetable alerts |

### Scheduling, Dynamic Reallocation & Benchmarks
| Method | Endpoint | Roles | Description |
|---|---|---|---|
| `GET` | `/api/timetables` | Auth | List all timetables |
| `POST` | `/api/timetables/generate` | `ADMIN`, `HOD` | Run OR-Tools CP-SAT optimization & independent validation |
| `GET` | `/api/timetables/{id}` | Auth | Retrieve full weekly schedule entries & metrics |
| `GET` | `/api/timetables/{id}/conflicts` | Auth | Run independent Java conflict verification |
| `GET` | `/api/timetables/{id}/statistics` | Auth | Room utilization, faculty workload & preference satisfaction % |
| `POST` | `/api/timetables/{id}/review` | `HOD`, `ADMIN` | Approve or reject timetable with comments |
| `POST` | `/api/timetables/{id}/publish` | `ADMIN` | Publish conflict-free timetable & notify faculty/students |
| `POST` | `/api/timetables/{id}/regenerate` | `ADMIN`, `HOD` | Clear and regenerate timetable creating new version snapshot |
| `POST` | `/api/timetables/{id}/reallocate/recommend` | `ADMIN`, `HOD` | Recommend substitute faculty / alternate rooms in **< 10s** |
| `POST` | `/api/timetables/{id}/reallocate/apply` | `ADMIN`, `HOD` | Atomically apply reallocation with 0-conflict check & audit log |
| `GET` | `/api/timetables/{id}/reallocations` | Auth | View dynamic reallocation audit log & latency metrics |
| `GET` | `/api/timetables/benchmark` | `ADMIN`, `HOD` | Run 60-course / 32-room multi-department benchmark suite |

### Agentic AI Orchestration
| Method | Endpoint | Roles | Description |
|---|---|---|---|
| `GET` | `/api/agent/capabilities` | Auth | Inspect configured LLM/fallback mode, max step budget (8), and read-only/dry-run tools |
| `POST` | `/api/agent/execute` | `ADMIN`, `HOD` (own dept) | Execute LangGraph cyclic LLM / fallback workflow without holding an open DB transaction |
| `POST` | `/api/agent/runs/{runId}/approve` | `ADMIN`, `HOD` (own dept; `ADMIN` only for publish) | Re-validate stored preview against live DB & other published timetables and apply atomically (`409` `REJECTED_STALE` if stale) |
| `POST` | `/api/agent/runs/{runId}/reject` | `ADMIN`, `HOD` (own dept) | Reject proposed action and leave DB unchanged |
| `GET` | `/api/agent/audit-logs` | `ADMIN`, `HOD` | Retrieve recent persisted agent runs and human decisions |

## 2. Python FastAPI AI Engine Endpoints (`http://localhost:8001`)
All `/api/v1/*` endpoints require header `X-Internal-Token` matching `SCHEDULER_INTERNAL_TOKEN` (fail-closed `503` if unconfigured, `401` if invalid/missing); `/health` remains public.
- `GET /health` — Engine status (public health check)
- `POST /api/v1/schedule` — Google OR-Tools CP-SAT solver (enforcing hard constraints including `max_weekly_hours` and external published bookings + 8 weighted soft constraints)
- `POST /api/v1/validate` — Independent post-solve conflict validator
- `POST /api/v1/reallocate` — Qualified-only dynamic reallocation recommender with coordinated batch recovery and cross-semester published booking checks
- `GET /api/v1/agent/capabilities` — Agent tool registry and LLM/fallback status
- `POST /api/v1/agent/execute` — LangGraph cyclic tool-calling agent with automatic keyword fallback, `UNAUTHORIZED` default role, and 8-step code cap
- `GET /api/v1/benchmark` — 5-department, 60-course, 32-room benchmark suite

## 3. Automated Test Suites
- **Python (`pytest -v` — 26 tests)**:
  - `tests/test_solver.py` (6 tests): parallel elective groups & preferences, room capacity infeasibility, `max_weekly_hours` hard constraint (solver + validator), external published timetable bookings (solver + validator), solver optimality bounds/smart greedy baseline check, and 60-course / 32-room multi-department benchmark.
  - `tests/test_agent.py` (8 tests): HITL leave recovery, multi-class batch leave recovery (qualified-only substitutes + unresolved classes + workload cap), cross-semester published bookings on leave & room outage, unknown/ambiguous teacher & missing/relative day/room clarification (no guessing), infeasibility self-diagnosis, and prompt-injection/role guardrails.
  - `tests/test_agent_llm.py` (8 offline fake-LLM tests, zero network): multi-step leave recovery via `dry_run_id` only, rejection of forged payloads/unknown `dry_run_id`/disallowed write tools, unknown teacher clarification, 8-step cap enforced in code (`STEP_LIMIT_REACHED`), LLM failure automatic fallback with trace reporting, no-API-key fallback, HOD publish-role blocking in code, and disruption tool rejection of missing day/unknown faculty ID.
  - `tests/test_main_security.py` (4 tests): public `/health` without token, fail-closed `503` when `SCHEDULER_INTERNAL_TOKEN` unset, `401` on missing/wrong `X-Internal-Token` and `200` on valid token, and `actor_role="UNAUTHORIZED"` default blocked by guardrails.
- **Java (`mvn test` — 18 tests, including real PostgreSQL 18.6)**:
  - `SecurityHardeningTest` (9 tests): public registration rejects `ADMIN`/`HOD`/`FACULTY`, student-only default registration, `JwtService` rejects blank/short secrets, student blocked from faculty availability/preferences, faculty blocked from editing another faculty's availability/preferences, HOD blocked from cross-department agent execute/approve/reject, HOD HTTP `403` across all 5 normal cross-department endpoints, `AppConfig` `RestTemplate` internal token validation + `X-Internal-Token` header injection, and expired agent approval rejected as `REJECTED_STALE`.
  - `AgentPostgresIntegrationTest` (5 real-PostgreSQL tests): V6 `NEEDS_CLARIFICATION` persistence, `STEP_LIMIT_REACHED` (`llm_tool_calling`) persistence, exact preview approval without calling solver + `REJECTED_STALE` on live availability change, atomic 2-class batch leave recovery with `EXTERNAL_FACULTY_OVERLAP`/`EXTERNAL_ROOM_OVERLAP` rejection against another `PUBLISHED` timetable in the same semester, and transaction rollback (`ELECTIVE_SYNC_VIOLATION`) when reallocation attempts to move one parallel elective alone.
  - `TimetableConflictValidatorTest` (3 tests): faculty overlap & room capacity violation, full hard-invariant checks (`ELECTIVE_SYNC_VIOLATION`, `FACULTY_UNAVAILABLE`, `FACULTY_UNQUALIFIED`, `NON_CONSECUTIVE_SLOTS`, `SESSION_COUNT_MISMATCH`), and `DURATION_MISMATCH`.
  - `TimetableSystemApplicationTests` (1 test): full Spring Boot + Flyway `V1`–`V7` + PostgreSQL context load.

# AI-Driven Automated University Course Scheduling and Dynamic Resource Allocation System (UniSchedule AI)

A constraint-based university course scheduling and dynamic resource allocation platform built with **Java Spring Boot**, **PostgreSQL + Flyway**, **Python FastAPI + Google OR-Tools CP-SAT**, and **React + Vite + Tailwind CSS + Recharts**.

## Key Capabilities & Verified Benchmark Results

1. **Unified Constraint-Based 3NF Data Model** (`V1`–`V7` Flyway migrations):
   - Maps faculty availability & preferences, room capacities, laboratory equipment (`room_features` / `course_offering_required_features`), cross-department faculty course qualifications, **student elective groups** (`elective_groups` / `elective_group_offerings`), and PostgreSQL reporting views (`V7`).
2. **AI Optimization Engine (Google OR-Tools CP-SAT)**:
   - Enforces **100% compliance on all hard constraints** (faculty/room/section overlap across every occupied slot, bookings in other published timetables in the same semester, faculty `max_weekly_hours`, capacity, breaks, lab equipment, consecutive multi-period slots, and synchronized parallel elective groups), backed by independent Python + Java validators and PostgreSQL `UNIQUE` constraints.
   - Optimizes 8 weighted soft constraints (seed 42: **88.03% faculty preference satisfaction** vs. >85% target; **+72.26% active classroom utilization gain** vs. static baseline and **+5.56%** vs. preference-aware greedy packing).
3. **Dynamic Reallocation Module (< 10 Seconds SLA)**:
   - Handles sudden `FACULTY_LEAVE`, `ROOM_UNAVAILABLE`, and `SPECIAL_EVENT` disruptions on live timetables with qualified-only substitutes, cross-semester published booking checks, elective-group sync checks, and atomic multi-class batch recovery.
   - Recommends ranked substitute faculty, alternate rooms, or zero-disruption slot moves in **< 2 ms** (seed 42 benchmark: 0.74 ms leave / 1.14 ms room) and applies changes atomically with zero conflicts.
4. **Multi-Department Benchmark Suite (60 Courses · 32 Rooms · 5 Departments)**:
   - Compares static round-robin and smart greedy packing baselines vs. the OR-Tools CP-SAT optimizer (`scheduler-engine/benchmarks/run_benchmark.py`), reporting optimality bounds/gaps and multi-seed statistics in `docs/benchmark_report.md`.
5. **Agentic AI Command Center (LangGraph `StateGraph` + Safety Guardrails + Human-in-the-Loop)**:
   - Autonomous multi-step workflows (`DISRUPTION_RECOVERY`, `OPTIMIZE_AND_AUDIT`, `UTILIZATION_REPORT`, `PUBLISH_CHECK`) calling read-only/dry-run scheduling & verification tools (`scheduler-engine/app/agent_graph.py`).
   - Enforces guardrails (`GR-01` prompt-injection filter, `GR-02` RBAC, `GR-03` step budget, `GR-04` zero-conflict invariant, `GR-05` mandatory HITL approval gate) plus `X-Internal-Token` service authentication and PostgreSQL audit logging (`V5`–`V6`). Full documentation in [docs/agentic_ai_architecture.md](docs/agentic_ai_architecture.md).

| Seed 42 Benchmark (60 Courses · 32 Rooms · 5 Depts) | Baseline Static | Greedy Smart Baseline | AI OR-Tools CP-SAT | Target |
|---|---|---|---|---|
| **Hard Scheduling Conflicts** | 0 | 0 | **0** | 0 (100% Compliance) |
| **Active Classroom Utilization** | 13.88% (31 rooms) | 22.65% (19 rooms) | **23.91% (18 rooms · 13 freed)** | >= +20% Gain vs. static (+72.26%) |
| **Average Seat Fill Efficiency** | 69.01% | 87.36% | **86.23%** | Maximize |
| **Faculty Preference Satisfaction** | 67.61% | 98.59% | **88.03%** | > 85% |
| **Dynamic Reallocation Latency** | N/A | N/A | **0.74 ms** (Leave, 4 candidates) / **1.14 ms** (Room, 5 candidates) | < 10,000 ms (10s SLA) |

> Experimental results on synthetic datasets; see [docs/benchmark_report.md](docs/benchmark_report.md) for solver optimality gaps (`FEASIBLE`, 25 s budget) and 5-seed statistics.

## Local Setup Guide

### 1. PostgreSQL Database & Local Secrets
Create an empty database named `timetable_db` on PostgreSQL (`localhost:5432`). Configure credentials via environment variables (`DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`, `SCHEDULER_INTERNAL_TOKEN`) or copy `timetable-system/src/main/resources/application-local.yaml.example` to git-ignored `timetable-system/src/main/resources/application-local.yaml` and fill in your local PostgreSQL password, a random 32+ character `app.jwt.secret`, and a shared `app.scheduler.internal-token` matching `SCHEDULER_INTERNAL_TOKEN` in `scheduler-engine/.env`.
Flyway automatically applies `V1`–`V7` and seeds sample university data on startup.

### 2. Python AI Scheduling & Reallocation Engine
```powershell
cd scheduler-engine
python -m venv .venv
.\.venv\Scripts\pip install -r requirements.txt
# Configure SCHEDULER_INTERNAL_TOKEN (required) and optional LLM_PROVIDER, LLM_MODEL, LLM_API_KEY in .env (see .env.example)
# Without LLM_API_KEY, the agent automatically uses the deterministic keyword fallback router.
.\.venv\Scripts\uvicorn app.main:app --reload --port 8001 --env-file .env
```
- Run tests: `.\.venv\Scripts\python -m pytest -v`
- Run 60-course / 32-room benchmark: `.\.venv\Scripts\python benchmarks/run_benchmark.py`

### 3. Spring Boot Backend (IntelliJ IDEA)
- Open the project root in **IntelliJ IDEA** (JDK 21+, Maven Bundled, Annotation Processing enabled for Lombok).
- Run `TimetableSystemApplication` (starts on `http://localhost:8080`).

### 4. React Frontend
```powershell
cd frontend
npm install
npm run dev
```
Open `http://localhost:5173`. (On Windows, you can also run `.\start-local.ps1` to start both the Python engine and React frontend together.)

## Seeded Demo Accounts (Password: `password123`)

| Role | Email |
|---|---|
| **ADMIN** | `admin@university.edu` |
| **HOD (CSE)** | `hod.cse@university.edu` |
| **FACULTY** | `f.sharma@university.edu` |
| **STUDENT** | `student.cse@university.edu` |

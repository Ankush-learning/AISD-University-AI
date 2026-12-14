# AI-Driven Automated University Course Scheduling and Dynamic Resource Allocation System (UniSchedule AI)

A constraint-based university course scheduling and dynamic resource allocation platform built with **Java Spring Boot**, **PostgreSQL + Flyway**, **Python FastAPI + Google OR-Tools CP-SAT**, and **React + Vite + Tailwind CSS + Recharts**.

## Key Capabilities & Verified Benchmark Results

1. **Unified Constraint-Based 3NF Data Model** (`V1`–`V4` Flyway migrations, 26 normalized tables):
   - Maps faculty availability & preferences, room capacities, laboratory equipment (`room_features` / `course_offering_required_features`), cross-department faculty course qualifications, and **student elective groups** (`elective_groups` / `elective_group_offerings`).
2. **AI Optimization Engine (Google OR-Tools CP-SAT)**:
   - Enforces **100% compliance on all 11 hard constraints** (faculty/room/section overlap across every occupied slot, capacity, breaks, lab equipment, consecutive multi-period slots, and synchronized parallel elective groups), backed by independent Python + Java validators and PostgreSQL `UNIQUE` constraints.
   - Optimizes 8 weighted soft constraints (**97.18% faculty preference satisfaction** vs. >85% target; **+210.01% active classroom utilization improvement** vs. >=20% target).
3. **Dynamic Reallocation Module (< 10 Seconds SLA)**:
   - Handles sudden `FACULTY_LEAVE`, `ROOM_UNAVAILABLE`, and `SPECIAL_EVENT` disruptions on live timetables.
   - Recommends ranked substitute faculty, alternate rooms, or zero-disruption slot moves in **< 1 ms** and applies changes atomically with zero conflicts.
4. **Multi-Department Benchmark Suite (60 Courses · 32 Rooms · 5 Departments)**:
   - Compares a static baseline scheduler vs. the OR-Tools CP-SAT optimizer (`scheduler-engine/benchmarks/run_benchmark.py` and in-app Analytics dashboard).
5. **Agentic AI Command Center (LangGraph `StateGraph` + Safety Guardrails + Human-in-the-Loop)**:
   - Autonomous multi-step workflows (`DISRUPTION_RECOVERY`, `OPTIMIZE_AND_AUDIT`, `UTILIZATION_REPORT`, `PUBLISH_CHECK`) calling 6 integrated scheduling & verification tools (`scheduler-engine/app/agent_graph.py`).
   - Enforces 5 guardrails (`GR-01` prompt-injection filter, `GR-02` RBAC, `GR-03` step budget, `GR-04` zero-conflict invariant, `GR-05` mandatory HITL approval gate) with immutable PostgreSQL audit logging (`V5__agent_audit_logs.sql`). Full documentation in [docs/agentic_ai_architecture.md](docs/agentic_ai_architecture.md).

| Benchmark Metric (60 Courses · 32 Rooms · 5 Depts) | Baseline Static | AI OR-Tools CP-SAT | Target |
|---|---|---|---|
| **Hard Scheduling Conflicts** | 0 | **0** | 0 (100% Compliance) |
| **Active Classroom Utilization** | 13.88% (31 rooms) | **43.03% (10 rooms · 21 freed)** | >= +20% Gain (+210.01%) |
| **Average Seat Fill Efficiency** | 69.01% | **90.34%** | Maximize (+30.91%) |
| **Faculty Preference Satisfaction** | 67.61% | **97.18%** | > 85% |
| **Dynamic Reallocation Latency** | N/A | **0.50 ms** (Leave) / **0.32 ms** (Room) | < 10,000 ms (10s SLA) |

## Local Setup Guide

### 1. PostgreSQL Database
Create an empty database named `timetable_db` on PostgreSQL (`localhost:5432`). Configure credentials via environment variables (`DB_URL`, `DB_USERNAME`, `DB_PASSWORD`) or create a git-ignored `timetable-system/src/main/resources/application-local.yaml`:
```yaml
spring:
  datasource:
    password: your_postgres_password
```
Flyway automatically applies `V1`–`V4` and seeds sample university data on startup.

### 2. Python AI Scheduling & Reallocation Engine
```powershell
cd scheduler-engine
python -m venv .venv
.\.venv\Scripts\pip install -r requirements.txt
.\.venv\Scripts\uvicorn app.main:app --reload --port 8001
```
- Run tests: `.\.venv\Scripts\pytest -v`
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

# API Documentation & Test Case Specification

## 1. Spring Boot REST API Endpoints (`http://localhost:8080`)

### Authentication
| Method | Endpoint | Roles | Description |
|---|---|---|---|
| `POST` | `/api/auth/register` | Public | Register a new user (`ADMIN`, `HOD`, `FACULTY`, `STUDENT`) and return JWT |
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
| `GET/PUT` | `/api/faculty/{id}/availability` | `ADMIN`, `FACULTY` | View/update unavailable time slots |
| `GET/PUT` | `/api/faculty/{id}/preferences` | `ADMIN`, `FACULTY` | View/update preferred/avoided teaching hours |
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

## 2. Python FastAPI AI Engine Endpoints (`http://localhost:8000`)
- `GET /health` — Engine status
- `POST /api/v1/schedule` — Google OR-Tools CP-SAT solver (11 hard constraints + 8 weighted soft constraints)
- `POST /api/v1/validate` — Independent post-solve conflict validator
- `POST /api/v1/reallocate` — Sub-second (< 10s SLA) dynamic reallocation recommender
- `GET /api/v1/benchmark` — 5-department, 60-course, 32-room benchmark suite

## 3. Automated Test Cases
- **TC-01 (`test_parallel_elective_groups_and_preferences`)**: Verifies 0 conflicts, synchronized parallel elective groups, faculty unavailability enforcement, >85% faculty preference satisfaction, and <10s substitute faculty recommendation.
- **TC-02 (`test_infeasible_due_to_insufficient_capacity`)**: Verifies accurate infeasibility diagnostics when room capacity < section student strength.
- **TC-03 (`test_multi_department_benchmark_objectives`)**: Runs the 60-course / 32-room / 5-department benchmark asserting 0 conflicts, ≥ 20% classroom utilization improvement, >85% faculty preference satisfaction, and <10s dynamic reallocation response time.
- **TC-04 (`TimetableConflictValidatorTest`)**: Independent Java unit test verifying faculty overlap and room capacity violation detection.

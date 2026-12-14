from app.models import (
    ScheduleRequest,
    TimeSlotInput,
    RoomInput,
    SectionInput,
    FacultyInput,
    CourseOfferingInput,
    ElectiveGroupInput,
    ReallocationRequest,
)
from app.solver import solve_timetable
from app.reallocator import recommend_reallocations
from benchmarks.run_benchmark import run_full_benchmark


def _sample_slots():
    return [
        TimeSlotInput(id=1, day_of_week=1, slot_index=1, start_time="09:00", end_time="10:00", duration_minutes=60, is_break=False),
        TimeSlotInput(id=2, day_of_week=1, slot_index=2, start_time="10:00", end_time="11:00", duration_minutes=60, is_break=False),
        TimeSlotInput(id=3, day_of_week=1, slot_index=3, start_time="11:00", end_time="12:00", duration_minutes=60, is_break=True),
        TimeSlotInput(id=4, day_of_week=1, slot_index=4, start_time="12:00", end_time="13:00", duration_minutes=60, is_break=False),
        TimeSlotInput(id=5, day_of_week=1, slot_index=5, start_time="13:00", end_time="14:00", duration_minutes=60, is_break=False),
        TimeSlotInput(id=6, day_of_week=2, slot_index=1, start_time="09:00", end_time="10:00", duration_minutes=60, is_break=False),
        TimeSlotInput(id=7, day_of_week=2, slot_index=2, start_time="10:00", end_time="11:00", duration_minutes=60, is_break=False),
    ]


def test_parallel_elective_groups_and_preferences():
    req = ScheduleRequest(
        department_id=1,
        semester_id=1,
        time_slots=_sample_slots(),
        rooms=[
            RoomInput(id=1, room_number="LH-101", capacity=60, room_type="CLASSROOM", feature_ids=[1]),
            RoomInput(id=2, room_number="LH-102", capacity=40, room_type="CLASSROOM", feature_ids=[1]),
            RoomInput(id=3, room_number="CS-LAB1", capacity=60, room_type="LAB", feature_ids=[1, 3]),
        ],
        sections=[SectionInput(id=1, name="CSE-3A", student_strength=56)],
        faculty=[
            FacultyInput(id=1, name="Prof. A", department_id=1, unavailable_slot_ids=[1], preferred_slot_ids=[2, 6, 7], qualified_course_ids=[1, 2]),
            FacultyInput(id=2, name="Prof. B", department_id=1, preferred_slot_ids=[4, 5, 6, 7], qualified_course_ids=[2, 3]),
            FacultyInput(id=3, name="Prof. C", department_id=1, preferred_slot_ids=[2, 4, 5, 6, 7], qualified_course_ids=[1, 3]),
        ],
        course_offerings=[
            CourseOfferingInput(
                id=1, course_id=1, course_code="CS301", course_title="Algorithms",
                section_id=1, faculty_id=1, sessions_per_week=1, duration_slots=1,
                session_type="LECTURE", required_room_type="CLASSROOM", required_feature_ids=[1]
            ),
            CourseOfferingInput(
                id=2, course_id=2, course_code="CS310", course_title="ML Elective",
                section_id=1, faculty_id=2, sessions_per_week=2, duration_slots=1,
                session_type="LECTURE", required_room_type="CLASSROOM", required_feature_ids=[1],
                elective_group_id=1,
            ),
            CourseOfferingInput(
                id=3, course_id=3, course_code="CS311", course_title="Security Elective",
                section_id=1, faculty_id=3, sessions_per_week=2, duration_slots=1,
                session_type="LECTURE", required_room_type="CLASSROOM", required_feature_ids=[1],
                elective_group_id=1,
            ),
        ],
        elective_groups=[
            ElectiveGroupInput(id=1, code="EL1", name="Basket A", section_id=1, offering_ids=[2, 3], must_be_parallel=True)
        ],
    )
    res = solve_timetable(req)
    assert res.solver_status in ("OPTIMAL", "FEASIBLE")
    assert res.conflict_count == 0
    assert res.faculty_preference_satisfaction_pct >= 85.0

    # Verify dynamic reallocation recommends qualified substitute under 10s
    alg_entry = next(e for e in res.entries if e.course_offering_id == 1)
    realloc = recommend_reallocations(ReallocationRequest(
        disruption_type="FACULTY_LEAVE",
        affected_faculty_id=1,
        affected_slot_ids=[alg_entry.start_time_slot_id],
        reason="Emergency leave",
        schedule_context=req,
        current_entries=res.entries,
    ))
    assert realloc.sla_under_10s_met is True
    assert realloc.affected_count == 1
    assert len(realloc.recommendations[0].candidates) >= 1


def test_infeasible_due_to_insufficient_capacity():
    req = ScheduleRequest(
        department_id=1,
        semester_id=1,
        time_slots=_sample_slots(),
        rooms=[RoomInput(id=1, room_number="SMALL-1", capacity=30, room_type="CLASSROOM")],
        sections=[SectionInput(id=1, name="CSE-1A", student_strength=60)],
        faculty=[FacultyInput(id=1, name="Prof. A")],
        course_offerings=[
            CourseOfferingInput(
                id=1, course_id=1, course_code="CS101", course_title="Programming",
                section_id=1, faculty_id=1, sessions_per_week=1, duration_slots=1,
                session_type="LECTURE", required_room_type="CLASSROOM"
            )
        ],
    )
    res = solve_timetable(req)
    assert res.solver_status == "INFEASIBLE"
    assert len(res.unscheduled_sessions) == 1


def test_multi_department_benchmark_objectives():
    report = run_full_benchmark()
    assert report["dataset_summary"]["courses"] >= 50
    assert report["dataset_summary"]["rooms"] >= 30
    assert report["improvements_and_targets"]["target_zero_conflicts_met"] is True
    assert report["improvements_and_targets"]["target_20pct_utilization_gain_met"] is True
    assert report["improvements_and_targets"]["target_85pct_faculty_pref_met"] is True
    assert report["dynamic_reallocation_benchmark"]["target_under_10s_sla_met"] is True

import random
from typing import List
from app.models import (
    ScheduleRequest,
    TimeSlotInput,
    RoomInput,
    SectionInput,
    FacultyInput,
    CourseOfferingInput,
    ElectiveGroupInput,
    ConstraintWeightInput,
)


def generate_multi_department_dataset(
    num_courses: int = 60,
    num_rooms: int = 32,
    seed: int = 42,
) -> ScheduleRequest:
    """
    Generates a realistic multi-department university dataset with:
    - 5 Departments (CSE, ECE, MECH, CIVIL, EEE)
    - >= 60 Courses (core lectures, 2-hour specialized labs, and parallel electives)
    - >= 32 Rooms (24 classrooms + 8 specialized laboratories across 4 buildings)
    - 40 Faculty with preferred windows, unavailability, and cross-dept qualifications
    - 12 Student Sections + 4 Parallel Elective Groups
    - Mon–Sat time grid (33 teaching slots + 6 lunch breaks = 39 slots)
    """
    rng = random.Random(seed)

    # 1. Mon–Sat Time Slots (Mon–Fri: 6 teaching + 1 lunch; Sat: 3 teaching)
    time_slots: List[TimeSlotInput] = []
    slot_id = 1
    for day in range(1, 7):
        periods = 7 if day <= 5 else 3
        for p in range(1, periods + 1):
            start_h = 8 + p
            end_h = 9 + p
            is_break = (p == 4)
            time_slots.append(TimeSlotInput(
                id=slot_id,
                day_of_week=day,
                slot_index=p,
                start_time=f"{start_h:02d}:00",
                end_time=f"{end_h:02d}:00",
                duration_minutes=60,
                is_break=is_break,
            ))
            slot_id += 1

    teaching_slots = [s for s in time_slots if not s.is_break]
    morning_slots = [s.id for s in teaching_slots if s.slot_index <= 3 and s.day_of_week <= 5]
    afternoon_slots = [s.id for s in teaching_slots if s.slot_index >= 5 and s.day_of_week <= 5]
    weekday_slots = [s.id for s in teaching_slots if s.day_of_week <= 5]

    # 2. Rooms (32 total: 24 classrooms + 8 labs across 4 buildings)
    # Features: 1=PROJECTOR, 2=SMARTBOARD, 3=CS_WORKSTATIONS, 4=ECE_BENCH, 5=MECH_CAD_RIG
    buildings = ["Block A", "Block B", "Block C", "Innovation Center"]
    rooms: List[RoomInput] = []
    num_labs = 8
    num_classrooms = max(24, num_rooms - num_labs)
    capacities = [50, 55, 60, 65, 70, 80, 100, 120]

    for i in range(1, num_classrooms + 1):
        cap = capacities[(i - 1) % len(capacities)]
        feats = [1, 2] if i % 2 == 0 else [1]
        rooms.append(RoomInput(
            id=i,
            room_number=f"LH-{100 + i}",
            building=buildings[(i - 1) % 3],
            capacity=cap,
            room_type="CLASSROOM",
            is_available=True,
            feature_ids=feats,
        ))

    lab_feature_cycle = [3, 3, 3, 4, 4, 5, 5, 3]
    for j in range(num_labs):
        rid = num_classrooms + j + 1
        lf = lab_feature_cycle[j % len(lab_feature_cycle)]
        rooms.append(RoomInput(
            id=rid,
            room_number=f"LAB-{201 + j}",
            building="Innovation Center",
            capacity=65,
            room_type="LAB",
            is_available=True,
            feature_ids=[1, lf],
        ))

    # 3. 12 Sections across 5 Departments
    dept_codes = ["CSE", "ECE", "MECH", "CIVIL", "EEE"]
    sections: List[SectionInput] = []
    sec_dept_map = {}
    sec_id = 1
    for d_idx, d_code in enumerate(dept_codes):
        count = 3 if d_idx < 2 else 2  # 3+3+2+2+2 = 12 sections
        for s_num in range(1, count + 1):
            sections.append(SectionInput(
                id=sec_id,
                name=f"{d_code}-S{s_num}",
                student_strength=rng.choice([45, 50, 55, 58]),
            ))
            sec_dept_map[sec_id] = d_idx + 1
            sec_id += 1

    # 4. 40 Faculty across 5 Departments (8 per dept)
    faculty: List[FacultyInput] = []
    fac_by_dept = {d: [] for d in range(1, 6)}
    for fid in range(1, 41):
        dept_id = ((fid - 1) % 5) + 1
        fac_by_dept[dept_id].append(fid)

        # Realistic preferred windows (e.g., morning or afternoon or Mon-Thu preference)
        mode = fid % 3
        if mode == 0:
            pref = list(morning_slots)
            avoid = [s.id for s in teaching_slots if s.day_of_week == 6]
        elif mode == 1:
            pref = list(afternoon_slots)
            avoid = [s.id for s in teaching_slots if s.slot_index == 1]
        else:
            pref = [s.id for s in teaching_slots if s.day_of_week <= 4]
            avoid = [s.id for s in teaching_slots if s.day_of_week == 6]

        # 2 realistic unavailable slots per faculty outside preferred set
        non_pref = [s.id for s in teaching_slots if s.id not in pref]
        unavail = rng.sample(non_pref, k=min(2, len(non_pref))) if non_pref else []

        faculty.append(FacultyInput(
            id=fid,
            name=f"Prof. {dept_codes[dept_id - 1]}-{fid:02d}",
            department_id=dept_id,
            max_weekly_hours=18,
            max_consecutive_hours=3,
            unavailable_slot_ids=unavail,
            preferred_slot_ids=pref,
            avoid_slot_ids=avoid,
            qualified_course_ids=[],
        ))

    faculty_by_id = {f.id: f for f in faculty}

    # 5. 60 Courses -> Course Offerings (44 Core Lectures + 8 Two-Hour Labs + 8 Parallel Electives = 60 courses)
    offerings: List[CourseOfferingInput] = []
    elective_groups: List[ElectiveGroupInput] = []

    course_id = 1
    off_id = 1
    fac_cursor = {d: 0 for d in range(1, 6)}

    def next_fac(dept_id: int) -> int:
        lst = fac_by_dept[dept_id]
        fid = lst[fac_cursor[dept_id] % len(lst)]
        fac_cursor[dept_id] += 1
        return fid

    # 44 core lecture courses distributed across the 12 sections
    for i in range(44):
        sec = sections[i % len(sections)]
        dept_id = sec_dept_map[sec.id]
        fid = next_fac(dept_id)
        d_code = dept_codes[dept_id - 1]

        offerings.append(CourseOfferingInput(
            id=off_id,
            course_id=course_id,
            course_code=f"{d_code}{100 + course_id}",
            course_title=f"{d_code} Core Course {course_id}",
            difficulty_level=rng.choice([2, 3, 4, 5]),
            section_id=sec.id,
            faculty_id=fid,
            sessions_per_week=2 if i % 2 == 0 else 3,
            duration_slots=1,
            session_type="LECTURE",
            required_room_type="CLASSROOM",
            required_feature_ids=[1],
        ))
        # Mark primary faculty + 2 dept peers qualified for substitute recommendations
        faculty_by_id[fid].qualified_course_ids.append(course_id)
        for peer in fac_by_dept[dept_id][:3]:
            if course_id not in faculty_by_id[peer].qualified_course_ids:
                faculty_by_id[peer].qualified_course_ids.append(course_id)
        course_id += 1
        off_id += 1

    # 8 specialized 2-hour laboratory courses
    lab_feat_by_dept = {1: 3, 2: 4, 3: 5, 4: 5, 5: 4}
    for i in range(8):
        sec = sections[i % len(sections)]
        dept_id = sec_dept_map[sec.id]
        fid = next_fac(dept_id)
        d_code = dept_codes[dept_id - 1]
        req_f = lab_feat_by_dept[dept_id]

        offerings.append(CourseOfferingInput(
            id=off_id,
            course_id=course_id,
            course_code=f"{d_code}{200 + i}L",
            course_title=f"{d_code} Laboratory {i + 1}",
            difficulty_level=3,
            section_id=sec.id,
            faculty_id=fid,
            sessions_per_week=1,
            duration_slots=2,
            session_type="LAB",
            required_room_type="LAB",
            required_feature_ids=[req_f],
        ))
        faculty_by_id[fid].qualified_course_ids.append(course_id)
        course_id += 1
        off_id += 1

    # 4 Parallel Elective Groups (2 elective courses per group = 8 elective courses -> total 60 courses)
    for g_idx in range(1, 5):
        sec = sections[(g_idx - 1) % len(sections)]
        dept_id = sec_dept_map[sec.id]
        d_code = dept_codes[dept_id - 1]
        g_oids = []
        # Pick 2 distinct faculty with overlapping weekday preference so parallel sync is clean
        f_pair = [fac_by_dept[dept_id][(g_idx * 2) % len(fac_by_dept[dept_id])],
                  fac_by_dept[dept_id][(g_idx * 2 + 1) % len(fac_by_dept[dept_id])]]
        for opt_idx, fid in enumerate(f_pair, start=1):
            offerings.append(CourseOfferingInput(
                id=off_id,
                course_id=course_id,
                course_code=f"{d_code}-EL{g_idx}{opt_idx}",
                course_title=f"{d_code} Elective Track {g_idx}.{opt_idx}",
                difficulty_level=4,
                section_id=sec.id,
                faculty_id=fid,
                sessions_per_week=2,
                duration_slots=1,
                session_type="LECTURE",
                required_room_type="CLASSROOM",
                required_feature_ids=[1],
                elective_group_id=g_idx,
            ))
            faculty_by_id[fid].qualified_course_ids.append(course_id)
            g_oids.append(off_id)
            course_id += 1
            off_id += 1

        elective_groups.append(ElectiveGroupInput(
            id=g_idx,
            code=f"EG-{d_code}-{g_idx}",
            name=f"{d_code} Elective Group {g_idx}",
            section_id=sec.id,
            offering_ids=g_oids,
            must_be_parallel=True,
        ))

    return ScheduleRequest(
        department_id=0,  # Multi-department campus-wide benchmark
        semester_id=1,
        time_limit_seconds=25,
        time_slots=time_slots,
        rooms=rooms,
        sections=sections,
        faculty=faculty,
        course_offerings=offerings,
        elective_groups=elective_groups,
        constraints=[
            ConstraintWeightInput(constraint_code="FACULTY_PREFERENCES", constraint_type="SOFT", weight=40, is_enabled=True),
            ConstraintWeightInput(constraint_code="MAX_ROOM_UTILIZATION", constraint_type="SOFT", weight=30, is_enabled=True),
            ConstraintWeightInput(constraint_code="MIN_STUDENT_GAPS", constraint_type="SOFT", weight=10, is_enabled=True),
            ConstraintWeightInput(constraint_code="MIN_FACULTY_OVERLOAD", constraint_type="SOFT", weight=15, is_enabled=True),
            ConstraintWeightInput(constraint_code="EVEN_SUBJECT_SPREAD", constraint_type="SOFT", weight=12, is_enabled=True),
        ],
    )

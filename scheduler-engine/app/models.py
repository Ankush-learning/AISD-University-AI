from typing import List, Optional, Dict
from pydantic import BaseModel, Field


class TimeSlotInput(BaseModel):
    id: int
    day_of_week: int  # 1=Mon .. 6=Sat
    slot_index: int
    start_time: str
    end_time: str
    duration_minutes: int
    is_break: bool = False


class RoomInput(BaseModel):
    id: int
    room_number: str
    building: str = "Main Block"
    capacity: int
    room_type: str  # CLASSROOM, LAB, AUDITORIUM, SEMINAR_HALL
    is_available: bool = True
    feature_ids: List[int] = Field(default_factory=list)


class SectionInput(BaseModel):
    id: int
    name: str
    student_strength: int


class FacultyInput(BaseModel):
    id: int
    name: str
    department_id: Optional[int] = None
    max_weekly_hours: int = 18
    max_consecutive_hours: int = 3
    unavailable_slot_ids: List[int] = Field(default_factory=list)
    preferred_slot_ids: List[int] = Field(default_factory=list)
    avoid_slot_ids: List[int] = Field(default_factory=list)
    qualified_course_ids: List[int] = Field(default_factory=list)


class CourseOfferingInput(BaseModel):
    id: int
    course_id: int
    course_code: str
    course_title: str
    difficulty_level: int = 3
    section_id: int
    faculty_id: int
    sessions_per_week: int
    duration_slots: int = 1
    session_type: str = "LECTURE"  # LECTURE, LAB, TUTORIAL
    required_room_type: str = "CLASSROOM"
    required_feature_ids: List[int] = Field(default_factory=list)
    preferred_slot_id: Optional[int] = None
    elective_group_id: Optional[int] = None


class ElectiveGroupInput(BaseModel):
    id: int
    code: str
    name: str
    section_id: int
    offering_ids: List[int] = Field(default_factory=list)
    must_be_parallel: bool = True


class ConstraintWeightInput(BaseModel):
    constraint_code: str
    constraint_type: str = "SOFT"
    weight: int = 10
    is_enabled: bool = True


class ExternalBookingInput(BaseModel):
    timetable_id: int
    timetable_name: str = ""
    faculty_id: int
    room_id: int
    time_slot_id: int


class ScheduleRequest(BaseModel):
    department_id: int
    semester_id: int
    time_limit_seconds: int = 30
    time_slots: List[TimeSlotInput]
    rooms: List[RoomInput]
    sections: List[SectionInput]
    faculty: List[FacultyInput]
    course_offerings: List[CourseOfferingInput]
    elective_groups: List[ElectiveGroupInput] = Field(default_factory=list)
    constraints: List[ConstraintWeightInput] = Field(default_factory=list)
    external_bookings: List[ExternalBookingInput] = Field(default_factory=list)


class ScheduledEntryOutput(BaseModel):
    entry_id: Optional[int] = None
    course_offering_id: int
    room_id: int
    start_time_slot_id: int
    occupied_time_slot_ids: List[int]
    duration_slots: int
    faculty_id: int
    section_id: int
    elective_group_id: Optional[int] = None


class ConflictDetail(BaseModel):
    conflict_type: str
    message: str
    time_slot_id: Optional[int] = None
    course_offering_id: Optional[int] = None


class UnscheduledSession(BaseModel):
    course_offering_id: int
    course_code: str
    reason: str


class ScheduleResponse(BaseModel):
    solver_status: str  # OPTIMAL, FEASIBLE, INFEASIBLE, MODEL_INVALID, UNKNOWN
    objective_score: float = 0.0
    solve_time_seconds: float = 0.0
    conflict_count: int = 0
    conflicts: List[ConflictDetail] = Field(default_factory=list)
    entries: List[ScheduledEntryOutput] = Field(default_factory=list)
    room_utilization_pct: float = 0.0
    active_room_utilization_pct: float = 0.0
    active_rooms_used: int = 0
    faculty_utilization_pct: float = 0.0
    faculty_preference_satisfaction_pct: float = 100.0
    warnings: List[str] = Field(default_factory=list)
    unscheduled_sessions: List[UnscheduledSession] = Field(default_factory=list)
    statistics: Dict[str, float] = Field(default_factory=dict)


# ============================================================================
# Dynamic Reallocation Models (< 10 seconds SLA)
# ============================================================================

class ReallocationRequest(BaseModel):
    disruption_type: str  # FACULTY_LEAVE, ROOM_UNAVAILABLE, SPECIAL_EVENT
    affected_faculty_id: Optional[int] = None
    affected_room_id: Optional[int] = None
    affected_day_of_week: Optional[int] = None
    affected_slot_ids: List[int] = Field(default_factory=list)
    reason: str = ""
    schedule_context: ScheduleRequest
    current_entries: List[ScheduledEntryOutput]


class ReallocationCandidate(BaseModel):
    strategy: str  # SUBSTITUTE_FACULTY, ALTERNATE_ROOM, RESCHEDULE_SLOT
    score: float
    substitute_faculty_id: Optional[int] = None
    substitute_faculty_name: Optional[str] = None
    alternate_room_id: Optional[int] = None
    alternate_room_number: Optional[str] = None
    new_start_slot_id: Optional[int] = None
    new_occupied_slot_ids: List[int] = Field(default_factory=list)
    explanation: str


class AffectedEntryReallocation(BaseModel):
    entry_id: Optional[int] = None
    course_offering_id: int
    course_code: str
    section_name: str
    current_faculty_name: str
    current_room_number: str
    current_slot_label: str
    candidates: List[ReallocationCandidate] = Field(default_factory=list)


class PlannedReplacement(BaseModel):
    entry_id: Optional[int] = None
    course_offering_id: int
    course_code: str
    section_name: str
    current_slot_label: str
    expected_faculty_id: int
    expected_room_id: int
    expected_start_slot_id: int
    expected_occupied_slot_ids: List[int] = Field(default_factory=list)
    strategy: str
    score: float
    substitute_faculty_id: Optional[int] = None
    substitute_faculty_name: Optional[str] = None
    alternate_room_id: Optional[int] = None
    alternate_room_number: Optional[str] = None
    new_start_slot_id: Optional[int] = None
    new_occupied_slot_ids: List[int] = Field(default_factory=list)
    explanation: str


class UnresolvedEntry(BaseModel):
    entry_id: Optional[int] = None
    course_offering_id: int
    course_code: str
    section_name: str
    current_slot_label: str
    reason: str


class ReallocationResponse(BaseModel):
    disruption_type: str
    response_time_ms: float
    sla_under_10s_met: bool
    affected_count: int
    fully_resolvable: bool
    recommendations: List[AffectedEntryReallocation] = Field(default_factory=list)
    planned_replacements: List[PlannedReplacement] = Field(default_factory=list)
    unresolved_entries: List[UnresolvedEntry] = Field(default_factory=list)

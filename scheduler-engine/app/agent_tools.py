import re
from collections import defaultdict
from typing import Any, Dict, List, Literal, Optional, Type
from pydantic import BaseModel, ConfigDict, Field

from .models import (
    ScheduleRequest,
    ScheduledEntryOutput,
    ReallocationRequest,
)
from .solver import solve_timetable, compute_metrics
from .validator import validate_schedule
from .reallocator import recommend_reallocations


# ============================================================================
# Strict Pydantic Argument Schemas for LLM Tool Calls (extra="forbid")
# The model ONLY gets read-only and dry-run tools — NEVER DB writes, approvals,
# role changes, or raw schedule payloads.
# ============================================================================

class EmptyArgs(BaseModel):
    model_config = ConfigDict(extra="forbid")


class LookupEntitiesArgs(BaseModel):
    model_config = ConfigDict(extra="forbid")
    query: str = Field(..., min_length=1, max_length=120, description="Name, partial name, or room number to look up.")
    entity_type: Literal["faculty", "room", "all"] = Field(
        default="all",
        description="Whether to search faculty, rooms, or both.",
    )


class DiagnoseInfeasibilityArgs(BaseModel):
    model_config = ConfigDict(extra="forbid")
    dry_run_id: Optional[str] = Field(
        default=None,
        max_length=64,
        description="Optional infeasible optimization dry-run ID from this run.",
    )


class PlanDisruptionRecoveryArgs(BaseModel):
    model_config = ConfigDict(extra="forbid")
    disruption_type: Literal["FACULTY_LEAVE", "ROOM_UNAVAILABLE", "SPECIAL_EVENT"] = Field(
        ..., description="Type of disruption to analyze in dry-run mode."
    )
    affected_faculty_id: Optional[int] = Field(
        default=None, ge=1, description="Exact faculty ID from inspect_academic_state/lookup_entities (for FACULTY_LEAVE)."
    )
    affected_room_id: Optional[int] = Field(
        default=None, ge=1, description="Exact room ID from inspect_academic_state/lookup_entities (for ROOM_UNAVAILABLE/SPECIAL_EVENT)."
    )
    affected_day_of_week: Optional[int] = Field(
        default=None, ge=1, le=6, description="Explicit weekday 1=Monday .. 6=Saturday. Omit ONLY when all_week=true."
    )
    all_week: bool = Field(
        default=False,
        description="Set true ONLY if the user explicitly requested the entire week; never guess.",
    )
    reason: str = Field(default="Agent-detected disruption", max_length=180)


class AskClarificationArgs(BaseModel):
    model_config = ConfigDict(extra="forbid")
    question: str = Field(..., min_length=5, max_length=500, description="Clear question asking the user for missing or ambiguous details.")
    options: List[str] = Field(default_factory=list, max_length=30, description="Helpful candidate choices for the user.")


class ProposeActionArgs(BaseModel):
    """
    Strictly accepts ONLY the ID of a verified dry-run result produced earlier in this run.
    The server builds the entire action payload; the model NEVER writes entries, IDs, or slots.
    """
    model_config = ConfigDict(extra="forbid")
    dry_run_id: str = Field(
        ...,
        min_length=3,
        max_length=64,
        description="Exact dry_run_id returned earlier in this run by a conflict-free dry-run tool.",
    )


TOOL_ARGUMENT_MODELS: Dict[str, Type[BaseModel]] = {
    "inspect_academic_state": EmptyArgs,
    "lookup_entities": LookupEntitiesArgs,
    "run_cpsat_optimizer_dry_run": EmptyArgs,
    "diagnose_infeasibility": DiagnoseInfeasibilityArgs,
    "plan_disruption_recovery_dry_run": PlanDisruptionRecoveryArgs,
    "validate_live_schedule": EmptyArgs,
    "generate_utilization_report": EmptyArgs,
    "ask_clarification": AskClarificationArgs,
    "propose_action": ProposeActionArgs,
}


# ============================================================================
# Read-Only & Dry-Run Tool Implementations
# ============================================================================

def tool_inspect_academic_state(ctx: ScheduleRequest, current_entries: List[ScheduledEntryOutput]) -> Dict[str, Any]:
    """Read-only tool: summarizes departments, offerings, rooms, faculty, elective groups, and live entries."""
    lab_rooms = [r for r in ctx.rooms if r.room_type == "LAB" and r.is_available]
    classrooms = [r for r in ctx.rooms if r.room_type != "LAB" and r.is_available]
    teaching_slots = [s for s in ctx.time_slots if not s.is_break]
    return {
        "department_id": ctx.department_id,
        "semester_id": ctx.semester_id,
        "course_offerings_count": len(ctx.course_offerings),
        "elective_groups_count": len(ctx.elective_groups),
        "faculty_count": len(ctx.faculty),
        "sections_count": len(ctx.sections),
        "available_classrooms": len(classrooms),
        "available_labs": len(lab_rooms),
        "teaching_slots_per_week": len(teaching_slots),
        "live_scheduled_entries": len(current_entries),
        "external_published_bookings_count": len(ctx.external_bookings),
        "faculty_roster": [
            {"id": f.id, "name": f.name, "department_id": f.department_id, "max_weekly_hours": f.max_weekly_hours}
            for f in ctx.faculty[:30]
        ],
        "room_roster": [
            {"id": r.id, "room_number": r.room_number, "room_type": r.room_type, "capacity": r.capacity, "is_available": r.is_available}
            for r in ctx.rooms[:30]
        ],
    }


def tool_lookup_entities(
    ctx: ScheduleRequest,
    query: str,
    entity_type: str = "all",
) -> Dict[str, Any]:
    """Read-only lookup tool to verify exact or ambiguous faculty/room matches without guessing."""
    q = query.strip().lower()
    tokens = [t for t in re.findall(r"[a-z0-9\-]{2,}", q) if t not in ("dr", "prof", "professor", "mr", "ms", "mrs", "room", "lab")]

    fac_matches = []
    if entity_type in ("faculty", "all"):
        exact = [f for f in ctx.faculty if q in f.name.lower()]
        if exact:
            fac_matches = [{"id": f.id, "name": f.name, "department_id": f.department_id} for f in exact]
        elif tokens:
            for f in ctx.faculty:
                name_tokens = set(re.findall(r"[a-z]{3,}", f.name.lower()))
                if any(t in name_tokens for t in tokens):
                    fac_matches.append({"id": f.id, "name": f.name, "department_id": f.department_id})

    room_matches = []
    if entity_type in ("room", "all"):
        for r in ctx.rooms:
            rn = r.room_number.lower()
            if q == rn or q in rn or any(t == rn for t in tokens):
                room_matches.append({
                    "id": r.id,
                    "room_number": r.room_number,
                    "room_type": r.room_type,
                    "capacity": r.capacity,
                    "is_available": r.is_available,
                })

    return {
        "query": query,
        "faculty_matches": fac_matches,
        "faculty_ambiguous": len(fac_matches) > 1,
        "room_matches": room_matches,
        "room_ambiguous": len(room_matches) > 1,
        "all_faculty_names": [f.name for f in ctx.faculty[:25]],
        "all_room_numbers": [r.room_number for r in ctx.rooms[:25]],
    }


def tool_run_cpsat_optimizer(ctx: ScheduleRequest) -> Dict[str, Any]:
    """Read-only simulation tool: runs Google OR-Tools CP-SAT without persisting to DB yet."""
    res = solve_timetable(ctx)
    return {
        "solver_status": res.solver_status,
        "objective_score": res.objective_score,
        "solve_time_seconds": res.solve_time_seconds,
        "conflict_count": res.conflict_count,
        "entries_count": len(res.entries),
        "room_utilization_pct": res.room_utilization_pct,
        "active_rooms_used": res.active_rooms_used,
        "active_room_utilization_pct": res.active_room_utilization_pct,
        "faculty_utilization_pct": res.faculty_utilization_pct,
        "faculty_preference_satisfaction_pct": res.faculty_preference_satisfaction_pct,
        "warnings": res.warnings,
        "unscheduled_sessions": [u.model_dump() for u in res.unscheduled_sessions],
        "entries": [e.model_dump() for e in res.entries],
    }


def tool_diagnose_infeasibility(ctx: ScheduleRequest, unscheduled: List[Dict[str, Any]]) -> Dict[str, Any]:
    """Reasoning tool: analyzes root causes of infeasibility and proposes concrete constraint relaxations."""
    suggestions: List[str] = []
    max_room_cap = max((r.capacity for r in ctx.rooms if r.is_available), default=0)
    avail_labs = [r for r in ctx.rooms if r.room_type == "LAB" and r.is_available]

    for item in unscheduled:
        reason = item.get("reason", "")
        code = item.get("course_code", "Course")
        if "capacity" in reason.lower():
            suggestions.append(
                f"[{code}] Increase room capacity or split section below max campus room capacity ({max_room_cap})."
            )
        elif "max_weekly_hours" in reason.lower():
            suggestions.append(
                f"[{code}] Reassign one course offering to another qualified faculty member or raise max_weekly_hours."
            )
        elif "LAB" in reason or "features" in reason.lower():
            suggestions.append(
                f"[{code}] Equip an additional lab (currently {len(avail_labs)} available) or relax optional equipment tag."
            )
        elif "window" in reason.lower() or "faculty" in reason.lower():
            suggestions.append(
                f"[{code}] Relax 1–2 faculty unavailability blocks or assign a qualified co-instructor."
            )
        else:
            suggestions.append(f"[{code}] Review offering constraints: {reason}")

    if not suggestions:
        suggestions.append("Increase solver time limit or check simultaneous peak-slot bottlenecks across sections.")

    return {
        "infeasible_count": len(unscheduled),
        "root_causes": unscheduled,
        "recommended_relaxations": suggestions,
    }


def tool_validate_schedule_guardrail(
    ctx: ScheduleRequest, entries: List[ScheduledEntryOutput]
) -> Dict[str, Any]:
    """Safety verification tool: independently checks all hard constraints across every occupied slot."""
    conflicts = validate_schedule(ctx, entries)
    return {
        "valid": len(conflicts) == 0,
        "conflict_count": len(conflicts),
        "conflicts": [c.model_dump() for c in conflicts[:15]],
    }


def tool_plan_dynamic_reallocation(
    ctx: ScheduleRequest,
    current_entries: List[ScheduledEntryOutput],
    disruption_type: str,
    affected_faculty_id: Optional[int] = None,
    affected_room_id: Optional[int] = None,
    affected_day_of_week: Optional[int] = None,
    reason: str = "Agent-detected disruption",
) -> Dict[str, Any]:
    """Dynamic disruption tool: finds clash-free qualified substitutes/alternate rooms in batch dry-run mode."""
    req = ReallocationRequest(
        disruption_type=disruption_type,
        affected_faculty_id=affected_faculty_id,
        affected_room_id=affected_room_id,
        affected_day_of_week=affected_day_of_week,
        affected_slot_ids=[],
        reason=reason,
        schedule_context=ctx,
        current_entries=current_entries,
    )
    res = recommend_reallocations(req)
    return res.model_dump()


def tool_generate_utilization_report(
    ctx: ScheduleRequest, current_entries: List[ScheduledEntryOutput]
) -> Dict[str, Any]:
    """Analytics & executive reporting tool: evaluates room consolidation, faculty load balance, and preference satisfaction."""
    if not current_entries:
        return {
            "has_live_schedule": False,
            "summary": "No scheduled entries exist for this timetable yet. Run the Schedule Optimization Agent first.",
        }

    metrics = compute_metrics(ctx, current_entries)
    faculty_by_id = {f.id: f for f in ctx.faculty}

    fac_hours: Dict[int, int] = defaultdict(int)
    room_hours: Dict[int, int] = defaultdict(int)
    for e in current_entries:
        fac_hours[e.faculty_id] += len(e.occupied_time_slot_ids)
        room_hours[e.room_id] += len(e.occupied_time_slot_ids)

    overloaded_faculty = []
    underutilized_rooms = []
    teaching_slot_count = max(1, len([s for s in ctx.time_slots if not s.is_break]))

    for fid, hrs in fac_hours.items():
        fac = faculty_by_id.get(fid)
        if fac and hrs > fac.max_weekly_hours:
            overloaded_faculty.append({
                "faculty": fac.name,
                "assigned_hours": hrs,
                "max_weekly_hours": fac.max_weekly_hours,
            })

    for r in ctx.rooms:
        if r.is_available:
            used = room_hours.get(r.id, 0)
            util = round(100.0 * used / teaching_slot_count, 1)
            if used > 0 and util < 15.0:
                underutilized_rooms.append({"room": r.room_number, "utilization_pct": util})

    recommendations = []
    if metrics["faculty_preference_satisfaction_pct"] < 85.0:
        recommendations.append("Increase FACULTY_PREFERENCES soft weight above 35 and regenerate to exceed 85% satisfaction.")
    else:
        recommendations.append(
            f"Faculty preference satisfaction ({metrics['faculty_preference_satisfaction_pct']}%) exceeds the 85% institutional target."
        )
    if underutilized_rooms:
        recommendations.append(
            f"Consolidate {len(underutilized_rooms)} lightly used room(s) ({', '.join(u['room'] for u in underutilized_rooms[:4])}) to improve space efficiency."
        )
    if overloaded_faculty:
        recommendations.append(f"Rebalance workload for {len(overloaded_faculty)} overloaded faculty member(s).")

    return {
        "has_live_schedule": True,
        "metrics": metrics,
        "overloaded_faculty": overloaded_faculty,
        "underutilized_rooms": underutilized_rooms,
        "executive_recommendations": recommendations,
    }


TOOL_DESCRIPTIONS: Dict[str, str] = {
    "inspect_academic_state": "Read-only: inspect department/semester context, faculty roster (with IDs), room roster (with IDs), live entries count, and external published bookings.",
    "lookup_entities": "Read-only: look up faculty or room names/numbers to check whether a target exists or is ambiguous before taking action.",
    "run_cpsat_optimizer_dry_run": "Dry-run: run Google OR-Tools CP-SAT optimizer + independent validator without saving to DB; returns dry_run_id if feasible with 0 conflicts.",
    "diagnose_infeasibility": "Read-only: diagnose root causes and constraint relaxations for an infeasible optimization dry-run.",
    "plan_disruption_recovery_dry_run": "Dry-run: plan clash-free qualified-only batch recovery for FACULTY_LEAVE, ROOM_UNAVAILABLE, or SPECIAL_EVENT; requires explicit weekday (1..6) or all_week=true; returns dry_run_id if verified with 0 conflicts.",
    "validate_live_schedule": "Read-only: independently audit the live timetable across all hard constraints and other published semester timetables; returns a publish dry_run_id if valid.",
    "generate_utilization_report": "Read-only: compute room utilization, faculty workload balance, preference satisfaction, and recommendations.",
    "ask_clarification": "Terminal read-only: ask the user a clarifying question when teacher, room, or day is missing, unknown, relative ('today'/'tomorrow'), or ambiguous. Never guess.",
    "propose_action": "Terminal HITL gate: submit ONLY the exact dry_run_id returned earlier in this run for human approval. Server builds the action payload; never write raw entries or IDs.",
}


def build_llm_tool_specs() -> List[Dict[str, Any]]:
    specs: List[Dict[str, Any]] = []
    for name, model_cls in TOOL_ARGUMENT_MODELS.items():
        specs.append({
            "type": "function",
            "function": {
                "name": name,
                "description": TOOL_DESCRIPTIONS[name],
                "parameters": model_cls.model_json_schema(),
            },
        })
    return specs


LLM_TOOL_SPECS = build_llm_tool_specs()

TOOL_REGISTRY_DOCS = [
    {
        "name": name,
        "mutating": False,
        "description": desc,
    }
    for name, desc in TOOL_DESCRIPTIONS.items()
]

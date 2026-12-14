from collections import defaultdict
from typing import Any, Dict, List, Optional
import time

from .models import (
    ScheduleRequest,
    ScheduledEntryOutput,
    ReallocationRequest,
)
from .solver import solve_timetable, compute_metrics
from .validator import validate_schedule
from .reallocator import recommend_reallocations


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
        "active_rooms_used": res.active_rooms_used,
        "active_room_utilization_pct": res.active_room_utilization_pct,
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
    """Safety verification tool: independently checks all 11 hard constraints across every occupied slot."""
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
    """Dynamic disruption tool: finds clash-free substitutes/alternate rooms within < 10s SLA."""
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
    rooms_by_id = {r.id: r for r in ctx.rooms}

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
            f"Consolidate {len(underutilized_rooms)} lightly used room(s) ({', '.join(u['room'] for u in underutilized_rooms[:4])}) to improve energy & space efficiency."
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


TOOL_REGISTRY_DOCS = [
    {
        "name": "tool_inspect_academic_state",
        "mutating": False,
        "description": "Reads normalized academic entities, elective groups, room features, and live timetable state.",
    },
    {
        "name": "tool_run_cpsat_optimizer",
        "mutating": False,
        "description": "Runs Google OR-Tools CP-SAT constraint solver in dry-run mode to compute optimal clash-free schedule.",
    },
    {
        "name": "tool_diagnose_infeasibility",
        "mutating": False,
        "description": "Performs root-cause analysis on infeasible schedules and recommends concrete constraint relaxations.",
    },
    {
        "name": "tool_validate_schedule_guardrail",
        "mutating": False,
        "description": "Independently audits all 11 hard constraints across every occupied slot.",
    },
    {
        "name": "tool_plan_dynamic_reallocation",
        "mutating": False,
        "description": "Computes ranked substitute faculty, alternate rooms, or zero-disruption slot moves in < 10 seconds.",
    },
    {
        "name": "tool_generate_utilization_report",
        "mutating": False,
        "description": "Computes room utilization, faculty workload balance, preference satisfaction (>85%), and executive recommendations.",
    },
]

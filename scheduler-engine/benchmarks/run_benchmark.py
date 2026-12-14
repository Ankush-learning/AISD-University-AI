import json
import os
import sys
import time
from collections import defaultdict
from typing import Dict, List, Set

# Allow running directly via `python benchmarks/run_benchmark.py`
sys.path.insert(0, os.path.abspath(os.path.join(os.path.dirname(__file__), "..")))

from app.models import ScheduleRequest, ScheduledEntryOutput, ReallocationRequest
from app.solver import solve_timetable, build_valid_start_windows, compute_metrics
from app.validator import validate_schedule
from app.reallocator import recommend_reallocations
from benchmarks.dataset_generator import generate_multi_department_dataset


def baseline_static_scheduler(req: ScheduleRequest) -> Dict:
    """
    Simulates a traditional static / manual round-robin university timetable planner:
    - Allocates offerings chronologically across all available rooms (round-robin per department)
    - Does NOT consolidate rooms or optimize faculty preferences globally
    - Serves as the scientific baseline for measuring AI utilization & preference gains
    """
    t0 = time.perf_counter()
    sections_by_id = {s.id: s for s in req.sections}
    faculty_by_id = {f.id: f for f in req.faculty}
    groups_by_id = {g.id: g for g in req.elective_groups}

    fac_busy: Dict[int, Set[int]] = defaultdict(set)
    room_busy: Dict[int, Set[int]] = defaultdict(set)
    sec_busy: Dict[int, Set[int]] = defaultdict(set)
    entries: List[ScheduledEntryOutput] = []

    room_rr_idx = 0
    # Schedule parallel elective groups together first, then standalone offerings
    handled_oids = set()

    for g in req.elective_groups:
        if not g.must_be_parallel:
            continue
        group_offs = [o for o in req.course_offerings if o.id in g.offering_ids]
        if not group_offs:
            continue
        windows = build_valid_start_windows(req.time_slots, group_offs[0].duration_slots)
        sessions_needed = group_offs[0].sessions_per_week
        scheduled_count = 0

        for st_id, occ in windows.items():
            if scheduled_count >= sessions_needed:
                break
            occ_set = set(occ)
            if occ_set & sec_busy[g.section_id]:
                continue
            # Check all faculty in group are free & available
            if any(
                (occ_set & fac_busy[o.faculty_id]) or (occ_set & set(faculty_by_id[o.faculty_id].unavailable_slot_ids))
                for o in group_offs
            ):
                continue
            # Find distinct rooms round-robin
            chosen_rooms = []
            used_rids = set()
            for o in group_offs:
                eligible = [
                    r for r in req.rooms
                    if r.is_available and r.room_type == o.required_room_type
                    and set(o.required_feature_ids).issubset(set(r.feature_ids))
                    and not (occ_set & room_busy[r.id]) and r.id not in used_rids
                ]
                if not eligible:
                    chosen_rooms = []
                    break
                pick = eligible[room_rr_idx % len(eligible)]
                room_rr_idx += 1
                chosen_rooms.append(pick)
                used_rids.add(pick.id)
            if len(chosen_rooms) == len(group_offs):
                for o, r in zip(group_offs, chosen_rooms):
                    entries.append(ScheduledEntryOutput(
                        course_offering_id=o.id, room_id=r.id, start_time_slot_id=st_id,
                        occupied_time_slot_ids=occ, duration_slots=o.duration_slots,
                        faculty_id=o.faculty_id, section_id=o.section_id, elective_group_id=g.id,
                    ))
                    fac_busy[o.faculty_id].update(occ)
                    room_busy[r.id].update(occ)
                sec_busy[g.section_id].update(occ)
                scheduled_count += 1
        for o in group_offs:
            handled_oids.add(o.id)

    for off in req.course_offerings:
        if off.id in handled_oids:
            continue
        sec = sections_by_id[off.section_id]
        fac = faculty_by_id[off.faculty_id]
        windows = build_valid_start_windows(req.time_slots, off.duration_slots)
        eligible_rooms = [
            r for r in req.rooms
            if r.is_available and r.room_type == off.required_room_type
            and r.capacity >= sec.student_strength
            and set(off.required_feature_ids).issubset(set(r.feature_ids))
        ]
        placed = 0
        for st_id, occ in windows.items():
            if placed >= off.sessions_per_week:
                break
            occ_set = set(occ)
            if (occ_set & fac_busy[off.faculty_id]) or (occ_set & set(fac.unavailable_slot_ids)):
                continue
            if occ_set & sec_busy[off.section_id]:
                continue
            # Round-robin across rooms (typical manual/static department spread)
            chosen = None
            for offset in range(len(eligible_rooms)):
                cand = eligible_rooms[(room_rr_idx + offset) % len(eligible_rooms)]
                if not (occ_set & room_busy[cand.id]):
                    chosen = cand
                    room_rr_idx += 1
                    break
            if chosen:
                entries.append(ScheduledEntryOutput(
                    course_offering_id=off.id, room_id=chosen.id, start_time_slot_id=st_id,
                    occupied_time_slot_ids=occ, duration_slots=off.duration_slots,
                    faculty_id=off.faculty_id, section_id=off.section_id,
                ))
                fac_busy[off.faculty_id].update(occ)
                room_busy[chosen.id].update(occ)
                sec_busy[off.section_id].update(occ)
                placed += 1

    conflicts = validate_schedule(req, entries)
    metrics = compute_metrics(req, entries)
    return {
        "solve_time_seconds": round(time.perf_counter() - t0, 3),
        "conflict_count": len(conflicts),
        "entries_scheduled": len(entries),
        **metrics,
    }


def run_full_benchmark() -> Dict:
    dataset = generate_multi_department_dataset(num_courses=60, num_rooms=32, seed=42)

    baseline = baseline_static_scheduler(dataset)
    ai_res = solve_timetable(dataset)

    # Utilization improvement calculation (active classroom utilization %)
    base_util = baseline["active_room_utilization_pct"]
    ai_util = ai_res.active_room_utilization_pct
    util_improvement_pct = round(
        ((ai_util - base_util) / max(0.01, base_util)) * 100.0, 2
    )

    # Dynamic Reallocation Benchmark (Faculty Leave + Room Outage on live 60-course timetable)
    sample_entry = ai_res.entries[0]
    leave_res = recommend_reallocations(ReallocationRequest(
        disruption_type="FACULTY_LEAVE",
        affected_faculty_id=sample_entry.faculty_id,
        affected_slot_ids=[sample_entry.start_time_slot_id],
        reason="Sudden medical leave",
        schedule_context=dataset,
        current_entries=ai_res.entries,
    ))
    room_res = recommend_reallocations(ReallocationRequest(
        disruption_type="ROOM_UNAVAILABLE",
        affected_room_id=sample_entry.room_id,
        affected_slot_ids=[sample_entry.start_time_slot_id],
        reason="Projector & AC maintenance",
        schedule_context=dataset,
        current_entries=ai_res.entries,
    ))

    report = {
        "dataset_summary": {
            "departments": 5,
            "courses": len(dataset.course_offerings),
            "rooms": len(dataset.rooms),
            "faculty": len(dataset.faculty),
            "sections": len(dataset.sections),
            "elective_groups": len(dataset.elective_groups),
        },
        "baseline_static": {
            "conflict_count": baseline["conflict_count"],
            "active_rooms_used": int(baseline["active_rooms_used"]),
            "active_room_utilization_pct": base_util,
            "faculty_preference_satisfaction_pct": baseline["faculty_preference_satisfaction_pct"],
            "avg_seat_fill_pct": baseline["avg_seat_fill_pct"],
            "solve_time_seconds": baseline["solve_time_seconds"],
        },
        "ai_ortools_cpsat": {
            "solver_status": ai_res.solver_status,
            "conflict_count": ai_res.conflict_count,
            "active_rooms_used": ai_res.active_rooms_used,
            "active_room_utilization_pct": ai_util,
            "faculty_preference_satisfaction_pct": ai_res.faculty_preference_satisfaction_pct,
            "avg_seat_fill_pct": ai_res.statistics.get("avg_seat_fill_pct", 0.0),
            "solve_time_seconds": ai_res.solve_time_seconds,
            "objective_score": ai_res.objective_score,
        },
        "improvements_and_targets": {
            "classroom_utilization_improvement_pct": util_improvement_pct,
            "rooms_freed": int(baseline["active_rooms_used"]) - ai_res.active_rooms_used,
            "target_zero_conflicts_met": ai_res.conflict_count == 0,
            "target_20pct_utilization_gain_met": util_improvement_pct >= 20.0,
            "target_85pct_faculty_pref_met": ai_res.faculty_preference_satisfaction_pct >= 85.0,
        },
        "dynamic_reallocation_benchmark": {
            "faculty_leave_response_ms": leave_res.response_time_ms,
            "faculty_leave_candidates_found": len(leave_res.recommendations[0].candidates) if leave_res.recommendations else 0,
            "room_outage_response_ms": room_res.response_time_ms,
            "room_outage_candidates_found": len(room_res.recommendations[0].candidates) if room_res.recommendations else 0,
            "target_under_10s_sla_met": leave_res.sla_under_10s_met and room_res.sla_under_10s_met,
        },
    }
    return report


if __name__ == "__main__":
    result = run_full_benchmark()
    print(json.dumps(result, indent=2))
    out_path = os.path.join(os.path.dirname(__file__), "benchmark_results.json")
    with open(out_path, "w", encoding="utf-8") as f:
        json.dump(result, f, indent=2)
    print(f"\nSaved benchmark results to {out_path}")

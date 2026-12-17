import json
import os
import statistics
import sys
import time
from collections import defaultdict
from typing import Dict, List, Sequence, Set, Tuple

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


def baseline_greedy_smart_scheduler(req: ScheduleRequest) -> Dict:
    """
    Stronger heuristic baseline:
    - Sorts offerings (parallel electives & multi-slot labs first, constrained faculty first)
    - Tight-packs rooms by smallest sufficient capacity (consolidates rooms)
    - Scores valid windows by faculty preferences, avoid-slots, and day spread
    - Respects faculty max_weekly_hours and room capacity/features
    """
    t0 = time.perf_counter()
    sections_by_id = {s.id: s for s in req.sections}
    faculty_by_id = {f.id: f for f in req.faculty}
    slots_by_id = {s.id: s for s in req.time_slots}

    fac_busy: Dict[int, Set[int]] = defaultdict(set)
    fac_hours: Dict[int, int] = defaultdict(int)
    room_busy: Dict[int, Set[int]] = defaultdict(set)
    sec_busy: Dict[int, Set[int]] = defaultdict(set)
    course_sec_days: Dict[Tuple[int, int], Set[int]] = defaultdict(set)
    entries: List[ScheduledEntryOutput] = []
    handled_oids: Set[int] = set()

    def _window_score(fac_id: int, occ: List[int], sec_id: int, course_id: int) -> int:
        fac = faculty_by_id[fac_id]
        pref_set = set(fac.preferred_slot_ids)
        avoid_set = set(fac.avoid_slot_ids)
        score = 0
        for sid in occ:
            if sid in pref_set:
                score += 12
            if sid in avoid_set:
                score -= 15
            ts = slots_by_id[sid]
            if ts.day_of_week == 6 or ts.slot_index >= 7:
                score -= 3
        day = slots_by_id[occ[0]].day_of_week
        if day in course_sec_days[(course_id, sec_id)]:
            score -= 8
        return score

    # 1. Parallel elective groups first
    for g in req.elective_groups:
        if not g.must_be_parallel:
            continue
        group_offs = [o for o in req.course_offerings if o.id in g.offering_ids]
        if not group_offs:
            continue
        sec = sections_by_id[g.section_id]
        n_opts = max(1, len(group_offs))
        needed_cap = max(1, (sec.student_strength + n_opts - 1) // n_opts)
        windows = build_valid_start_windows(req.time_slots, group_offs[0].duration_slots)
        sessions_needed = group_offs[0].sessions_per_week

        for _ in range(sessions_needed):
            best_choice = None
            ranked_windows = sorted(
                windows.items(),
                key=lambda kv: sum(_window_score(o.faculty_id, kv[1], g.section_id, o.course_id) for o in group_offs),
                reverse=True,
            )
            for st_id, occ in ranked_windows:
                occ_set = set(occ)
                if occ_set & sec_busy[g.section_id]:
                    continue
                if any(
                    (occ_set & fac_busy[o.faculty_id])
                    or (occ_set & set(faculty_by_id[o.faculty_id].unavailable_slot_ids))
                    or (fac_hours[o.faculty_id] + o.duration_slots > faculty_by_id[o.faculty_id].max_weekly_hours)
                    for o in group_offs
                ):
                    continue
                chosen_rooms = []
                used_rids: Set[int] = set()
                for o in group_offs:
                    eligible = sorted(
                        [
                            r for r in req.rooms
                            if r.is_available
                            and r.room_type == o.required_room_type
                            and r.capacity >= needed_cap
                            and set(o.required_feature_ids).issubset(set(r.feature_ids))
                            and not (occ_set & room_busy[r.id])
                            and r.id not in used_rids
                        ],
                        key=lambda r: (0 if room_busy[r.id] else 1, r.capacity, r.id),
                    )
                    if not eligible:
                        chosen_rooms = []
                        break
                    chosen_rooms.append(eligible[0])
                    used_rids.add(eligible[0].id)
                if len(chosen_rooms) == len(group_offs):
                    best_choice = (st_id, occ, chosen_rooms)
                    break
            if not best_choice:
                break
            st_id, occ, chosen_rooms = best_choice
            day = slots_by_id[occ[0]].day_of_week
            for o, r in zip(group_offs, chosen_rooms):
                entries.append(ScheduledEntryOutput(
                    course_offering_id=o.id, room_id=r.id, start_time_slot_id=st_id,
                    occupied_time_slot_ids=occ, duration_slots=o.duration_slots,
                    faculty_id=o.faculty_id, section_id=o.section_id, elective_group_id=g.id,
                ))
                fac_busy[o.faculty_id].update(occ)
                fac_hours[o.faculty_id] += o.duration_slots
                room_busy[r.id].update(occ)
                course_sec_days[(o.course_id, g.section_id)].add(day)
            sec_busy[g.section_id].update(occ)
        for o in group_offs:
            handled_oids.add(o.id)

    # 2. Remaining offerings ordered by constraint tightness (labs/duration first, strength desc)
    remaining = [o for o in req.course_offerings if o.id not in handled_oids]
    remaining.sort(
        key=lambda o: (o.duration_slots, len(o.required_feature_ids), sections_by_id[o.section_id].student_strength),
        reverse=True,
    )
    for off in remaining:
        sec = sections_by_id[off.section_id]
        fac = faculty_by_id[off.faculty_id]
        windows = build_valid_start_windows(req.time_slots, off.duration_slots)
        eligible_rooms = sorted(
            [
                r for r in req.rooms
                if r.is_available
                and r.room_type == off.required_room_type
                and r.capacity >= sec.student_strength
                and set(off.required_feature_ids).issubset(set(r.feature_ids))
            ],
            key=lambda r: (r.capacity, r.id),
        )
        for _ in range(off.sessions_per_week):
            if fac_hours[off.faculty_id] + off.duration_slots > fac.max_weekly_hours:
                break
            ranked_windows = sorted(
                windows.items(),
                key=lambda kv: _window_score(off.faculty_id, kv[1], off.section_id, off.course_id),
                reverse=True,
            )
            placed_one = False
            for st_id, occ in ranked_windows:
                occ_set = set(occ)
                if (occ_set & fac_busy[off.faculty_id]) or (occ_set & set(fac.unavailable_slot_ids)):
                    continue
                if occ_set & sec_busy[off.section_id]:
                    continue
                # Prefer already-active tightest rooms to encourage consolidation cleanly
                room_candidates = sorted(
                    eligible_rooms,
                    key=lambda r: (0 if room_busy[r.id] else 1, r.capacity, r.id),
                )
                chosen = next((r for r in room_candidates if not (occ_set & room_busy[r.id])), None)
                if chosen:
                    entries.append(ScheduledEntryOutput(
                        course_offering_id=off.id, room_id=chosen.id, start_time_slot_id=st_id,
                        occupied_time_slot_ids=occ, duration_slots=off.duration_slots,
                        faculty_id=off.faculty_id, section_id=off.section_id,
                    ))
                    fac_busy[off.faculty_id].update(occ)
                    fac_hours[off.faculty_id] += off.duration_slots
                    room_busy[chosen.id].update(occ)
                    sec_busy[off.section_id].update(occ)
                    course_sec_days[(off.course_id, off.section_id)].add(slots_by_id[occ[0]].day_of_week)
                    placed_one = True
                    break
            if not placed_one:
                break

    conflicts = validate_schedule(req, entries)
    metrics = compute_metrics(req, entries)
    return {
        "solve_time_seconds": round(time.perf_counter() - t0, 3),
        "conflict_count": len(conflicts),
        "entries_scheduled": len(entries),
        **metrics,
    }


def _agg_mean_std(vals: Sequence[float]) -> Dict[str, float]:
    if not vals:
        return {"mean": 0.0, "std": 0.0, "min": 0.0, "max": 0.0}
    return {
        "mean": round(statistics.mean(vals), 2),
        "std": round(statistics.stdev(vals), 2) if len(vals) > 1 else 0.0,
        "min": round(min(vals), 2),
        "max": round(max(vals), 2),
    }


def run_multi_seed_benchmark(
    seeds: Sequence[int] = (42, 7, 19, 101, 2026),
    time_limit_seconds: int = 25,
) -> Dict:
    per_seed = []
    for seed in seeds:
        ds = generate_multi_department_dataset(num_courses=60, num_rooms=32, seed=seed)
        ds.time_limit_seconds = time_limit_seconds
        b_static = baseline_static_scheduler(ds)
        b_smart = baseline_greedy_smart_scheduler(ds)
        ai = solve_timetable(ds)
        per_seed.append({
            "seed": seed,
            "static_conflicts": b_static["conflict_count"],
            "static_active_room_util_pct": b_static["active_room_utilization_pct"],
            "static_pref_pct": b_static["faculty_preference_satisfaction_pct"],
            "smart_conflicts": b_smart["conflict_count"],
            "smart_active_rooms": int(b_smart["active_rooms_used"]),
            "smart_active_room_util_pct": b_smart["active_room_utilization_pct"],
            "smart_pref_pct": b_smart["faculty_preference_satisfaction_pct"],
            "smart_seat_fill_pct": b_smart["avg_seat_fill_pct"],
            "ai_status": ai.solver_status,
            "ai_conflicts": ai.conflict_count,
            "ai_active_rooms": ai.active_rooms_used,
            "ai_active_room_util_pct": ai.active_room_utilization_pct,
            "ai_total_room_util_pct": ai.room_utilization_pct,
            "ai_pref_pct": ai.faculty_preference_satisfaction_pct,
            "ai_seat_fill_pct": ai.statistics.get("avg_seat_fill_pct", 0.0),
            "ai_objective": ai.objective_score,
            "ai_best_bound": ai.statistics.get("best_objective_bound", 0.0),
            "ai_optimality_gap_pct": ai.statistics.get("optimality_gap_pct", 0.0),
            "ai_solver_wall_seconds": ai.statistics.get("solver_wall_time_seconds", ai.solve_time_seconds),
        })

    feasible_runs = [r for r in per_seed if r["ai_status"] in ("OPTIMAL", "FEASIBLE")]
    return {
        "seeds_tested": list(seeds),
        "time_limit_seconds_per_seed": time_limit_seconds,
        "feasible_runs": len(feasible_runs),
        "total_runs": len(per_seed),
        "runs": per_seed,
        "ai_aggregates": {
            "active_rooms_used": _agg_mean_std([r["ai_active_rooms"] for r in feasible_runs]),
            "active_room_utilization_pct": _agg_mean_std([r["ai_active_room_util_pct"] for r in feasible_runs]),
            "total_room_utilization_pct": _agg_mean_std([r["ai_total_room_util_pct"] for r in feasible_runs]),
            "avg_seat_fill_pct": _agg_mean_std([r["ai_seat_fill_pct"] for r in feasible_runs]),
            "faculty_preference_satisfaction_pct": _agg_mean_std([r["ai_pref_pct"] for r in feasible_runs]),
            "optimality_gap_pct": _agg_mean_std([r["ai_optimality_gap_pct"] for r in feasible_runs]),
            "all_zero_conflicts": len(feasible_runs) == len(per_seed) and all(r["ai_conflicts"] == 0 for r in feasible_runs),
        },
        "greedy_smart_aggregates": {
            "active_rooms_used": _agg_mean_std([r["smart_active_rooms"] for r in per_seed]),
            "active_room_utilization_pct": _agg_mean_std([r["smart_active_room_util_pct"] for r in per_seed]),
            "avg_seat_fill_pct": _agg_mean_std([r["smart_seat_fill_pct"] for r in per_seed]),
            "faculty_preference_satisfaction_pct": _agg_mean_std([r["smart_pref_pct"] for r in per_seed]),
            "total_conflicts_across_seeds": sum(r["smart_conflicts"] for r in per_seed),
        },
    }


def run_full_benchmark(include_multi_seed: bool = False) -> Dict:
    dataset = generate_multi_department_dataset(num_courses=60, num_rooms=32, seed=42)

    baseline = baseline_static_scheduler(dataset)
    greedy_smart = baseline_greedy_smart_scheduler(dataset)
    ai_res = solve_timetable(dataset)

    # Utilization improvement calculation (active classroom utilization %)
    base_util = baseline["active_room_utilization_pct"]
    smart_util = greedy_smart["active_room_utilization_pct"]
    ai_util = ai_res.active_room_utilization_pct
    util_improvement_pct = round(
        ((ai_util - base_util) / max(0.01, base_util)) * 100.0, 2
    )
    smart_util_improvement_pct = round(
        ((ai_util - smart_util) / max(0.01, smart_util)) * 100.0, 2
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
            "total_room_utilization_pct": baseline["room_utilization_pct"],
            "active_room_utilization_pct": base_util,
            "faculty_preference_satisfaction_pct": baseline["faculty_preference_satisfaction_pct"],
            "avg_seat_fill_pct": baseline["avg_seat_fill_pct"],
            "solve_time_seconds": baseline["solve_time_seconds"],
        },
        "baseline_greedy_smart": {
            "conflict_count": greedy_smart["conflict_count"],
            "active_rooms_used": int(greedy_smart["active_rooms_used"]),
            "total_room_utilization_pct": greedy_smart["room_utilization_pct"],
            "active_room_utilization_pct": smart_util,
            "faculty_preference_satisfaction_pct": greedy_smart["faculty_preference_satisfaction_pct"],
            "avg_seat_fill_pct": greedy_smart["avg_seat_fill_pct"],
            "solve_time_seconds": greedy_smart["solve_time_seconds"],
        },
        "ai_ortools_cpsat": {
            "solver_status": ai_res.solver_status,
            "conflict_count": ai_res.conflict_count,
            "active_rooms_used": ai_res.active_rooms_used,
            "total_room_utilization_pct": ai_res.room_utilization_pct,
            "active_room_utilization_pct": ai_util,
            "faculty_preference_satisfaction_pct": ai_res.faculty_preference_satisfaction_pct,
            "avg_seat_fill_pct": ai_res.statistics.get("avg_seat_fill_pct", 0.0),
            "solve_time_seconds": ai_res.solve_time_seconds,
            "solver_wall_time_seconds": ai_res.statistics.get("solver_wall_time_seconds", ai_res.solve_time_seconds),
            "objective_score": ai_res.objective_score,
            "best_objective_bound": ai_res.statistics.get("best_objective_bound", 0.0),
            "optimality_gap_pct": ai_res.statistics.get("optimality_gap_pct", 0.0),
        },
        "improvements_and_targets": {
            "classroom_utilization_improvement_pct": util_improvement_pct,
            "utilization_improvement_vs_smart_greedy_pct": smart_util_improvement_pct,
            "rooms_freed": int(baseline["active_rooms_used"]) - ai_res.active_rooms_used,
            "rooms_freed_vs_smart_greedy": int(greedy_smart["active_rooms_used"]) - ai_res.active_rooms_used,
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
    if include_multi_seed:
        report["multi_seed_summary"] = run_multi_seed_benchmark()
    return report


if __name__ == "__main__":
    result = run_full_benchmark(include_multi_seed=True)
    print(json.dumps(result, indent=2))
    out_path = os.path.join(os.path.dirname(__file__), "benchmark_results.json")
    with open(out_path, "w", encoding="utf-8") as f:
        json.dump(result, f, indent=2)
    print(f"\nSaved benchmark results to {out_path}")

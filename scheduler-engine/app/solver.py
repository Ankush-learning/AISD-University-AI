import time
from collections import defaultdict
from typing import Dict, List, Tuple, Optional
from ortools.sat.python import cp_model

from .models import (
    ScheduleRequest,
    ScheduleResponse,
    ScheduledEntryOutput,
    UnscheduledSession,
)
from .validator import validate_schedule


def _get_weight(request: ScheduleRequest, code: str, default: int) -> int:
    for c in request.constraints:
        if c.constraint_code == code:
            return c.weight if c.is_enabled else 0
    return default


def build_valid_start_windows(time_slots, duration_slots: int) -> Dict[int, List[int]]:
    """
    Returns mapping: start_slot_id -> list of consecutive occupied slot_ids.
    Only includes non-break slots on the same day with contiguous slot_index.
    """
    by_day = defaultdict(list)
    for ts in time_slots:
        by_day[ts.day_of_week].append(ts)

    valid_windows: Dict[int, List[int]] = {}
    for _, slots in by_day.items():
        slots_sorted = sorted(slots, key=lambda s: s.slot_index)
        by_idx = {s.slot_index: s for s in slots_sorted}
        for s in slots_sorted:
            if s.is_break:
                continue
            window = []
            ok = True
            for offset in range(duration_slots):
                nxt = by_idx.get(s.slot_index + offset)
                if nxt is None or nxt.is_break:
                    ok = False
                    break
                window.append(nxt.id)
            if ok:
                valid_windows[s.id] = window
    return valid_windows


def compute_metrics(
    request: ScheduleRequest,
    entries: List[ScheduledEntryOutput],
) -> Dict[str, float]:
    teaching_slots = [s for s in request.time_slots if not s.is_break]
    faculty_by_id = {f.id: f for f in request.faculty}
    rooms_by_id = {r.id: r for r in request.rooms}
    sections_by_id = {s.id: s for s in request.sections}

    occupied_slots_total = 0
    active_room_ids = set()
    pref_evaluated = 0
    pref_satisfied = 0
    seat_ratios = []

    for e in entries:
        occ = e.occupied_time_slot_ids
        occupied_slots_total += len(occ)
        active_room_ids.add(e.room_id)

        fac = faculty_by_id.get(e.faculty_id)
        if fac:
            pref_set = set(fac.preferred_slot_ids)
            avoid_set = set(fac.avoid_slot_ids)
            for sid in occ:
                pref_evaluated += 1
                if pref_set:
                    if sid in pref_set and sid not in avoid_set:
                        pref_satisfied += 1
                elif avoid_set:
                    if sid not in avoid_set:
                        pref_satisfied += 1
                else:
                    pref_satisfied += 1

        room = rooms_by_id.get(e.room_id)
        sec = sections_by_id.get(e.section_id)
        if room and sec and room.capacity > 0:
            seat_ratios.append(min(1.0, sec.student_strength / room.capacity))

    avail_rooms = max(1, len([r for r in request.rooms if r.is_available]))
    active_rooms_used = len(active_room_ids)
    num_t_slots = max(1, len(teaching_slots))

    total_room_util = round(100.0 * occupied_slots_total / (avail_rooms * num_t_slots), 2)
    active_room_util = round(
        100.0 * occupied_slots_total / (max(1, active_rooms_used) * num_t_slots), 2
    ) if active_rooms_used > 0 else 0.0

    assigned_fac_ids = {o.faculty_id for o in request.course_offerings} | {e.faculty_id for e in entries}
    scoped_faculty = [
        f for f in request.faculty
        if request.department_id == 0 or f.department_id == request.department_id or f.id in assigned_fac_ids
    ]
    total_fac_cap = max(1, sum(f.max_weekly_hours for f in scoped_faculty))
    fac_util = round(100.0 * occupied_slots_total / total_fac_cap, 2)
    pref_sat = round(100.0 * pref_satisfied / max(1, pref_evaluated), 2) if pref_evaluated > 0 else 100.0
    avg_seat_fill = round(100.0 * (sum(seat_ratios) / max(1, len(seat_ratios))), 2)

    return {
        "room_utilization_pct": total_room_util,
        "active_room_utilization_pct": active_room_util,
        "active_rooms_used": float(active_rooms_used),
        "faculty_utilization_pct": fac_util,
        "faculty_preference_satisfaction_pct": pref_sat,
        "avg_seat_fill_pct": avg_seat_fill,
        "total_occupied_slots": float(occupied_slots_total),
    }


def solve_timetable(request: ScheduleRequest) -> ScheduleResponse:
    start_time = time.perf_counter()

    if not request.course_offerings:
        return ScheduleResponse(
            solver_status="OPTIMAL",
            objective_score=0.0,
            solve_time_seconds=round(time.perf_counter() - start_time, 3),
            warnings=["No course offerings provided for scheduling."],
        )

    slots_by_id = {s.id: s for s in request.time_slots}
    teaching_slots = [s for s in request.time_slots if not s.is_break]
    sections_by_id = {s.id: s for s in request.sections}
    faculty_by_id = {f.id: f for f in request.faculty}
    rooms_by_id = {r.id: r for r in request.rooms}
    offerings_by_id = {o.id: o for o in request.course_offerings}
    groups_by_id = {g.id: g for g in request.elective_groups}

    # Map offering_id -> elective_group_id
    offering_to_group: Dict[int, Optional[int]] = {}
    for g in request.elective_groups:
        for oid in g.offering_ids:
            offering_to_group[oid] = g.id
    for o in request.course_offerings:
        if o.elective_group_id is not None:
            offering_to_group[o.id] = o.elective_group_id

    # External bookings from other PUBLISHED timetables in the same semester
    ext_fac_busy: Dict[int, Set[int]] = defaultdict(set)
    ext_fac_hours: Dict[int, int] = defaultdict(int)
    ext_room_busy: Dict[int, Set[int]] = defaultdict(set)
    for b in request.external_bookings:
        ext_fac_busy[b.faculty_id].add(b.time_slot_id)
        ext_fac_hours[b.faculty_id] += 1
        ext_room_busy[b.room_id].add(b.time_slot_id)

    # Pre-solve feasibility check
    unscheduled: List[UnscheduledSession] = []
    valid_rooms_for_offering: Dict[int, List] = {}
    valid_windows_for_offering: Dict[int, Dict[int, List[int]]] = {}

    # HARD CONSTRAINT 12 (pre-solve): Faculty total assigned weekly hours (incl. external published) <= max_weekly_hours
    assigned_hours_by_faculty: Dict[int, int] = defaultdict(int)
    offerings_by_faculty: Dict[int, List] = defaultdict(list)
    for off in request.course_offerings:
        assigned_hours_by_faculty[off.faculty_id] += off.sessions_per_week * off.duration_slots
        offerings_by_faculty[off.faculty_id].append(off)
    for fid, total_hrs in assigned_hours_by_faculty.items():
        fac = faculty_by_id.get(fid)
        ext_hrs = ext_fac_hours.get(fid, 0)
        if fac and (total_hrs + ext_hrs) > fac.max_weekly_hours:
            ext_note = f" plus {ext_hrs}h in other published timetables" if ext_hrs > 0 else ""
            for off in offerings_by_faculty[fid]:
                unscheduled.append(UnscheduledSession(
                    course_offering_id=off.id,
                    course_code=off.course_code,
                    reason=(
                        f"Faculty {fac.name} is assigned {total_hrs} weekly slot-hours{ext_note}, "
                        f"exceeding max_weekly_hours ({fac.max_weekly_hours})."
                    ),
                ))

    for off in request.course_offerings:
        sec = sections_by_id.get(off.section_id)
        fac = faculty_by_id.get(off.faculty_id)
        if not sec:
            unscheduled.append(UnscheduledSession(
                course_offering_id=off.id, course_code=off.course_code,
                reason=f"Section ID {off.section_id} not found.",
            ))
            continue
        if not fac:
            unscheduled.append(UnscheduledSession(
                course_offering_id=off.id, course_code=off.course_code,
                reason=f"Faculty ID {off.faculty_id} not found.",
            ))
            continue

        gid = offering_to_group.get(off.id)
        needed_cap = sec.student_strength
        if gid and gid in groups_by_id and groups_by_id[gid].must_be_parallel:
            n_opts = max(1, len(groups_by_id[gid].offering_ids))
            needed_cap = max(1, (needed_cap + n_opts - 1) // n_opts)

        req_feats = set(off.required_feature_ids)
        eligible_rooms = [
            r for r in request.rooms
            if r.is_available
            and r.room_type == off.required_room_type
            and r.capacity >= needed_cap
            and req_feats.issubset(set(r.feature_ids))
        ]
        if not eligible_rooms:
            unscheduled.append(UnscheduledSession(
                course_offering_id=off.id, course_code=off.course_code,
                reason=(
                    f"No available {off.required_room_type} with capacity >= {needed_cap} "
                    f"and required features {list(req_feats)}."
                ),
            ))
            continue

        windows = build_valid_start_windows(request.time_slots, off.duration_slots)
        unavail = set(fac.unavailable_slot_ids) | ext_fac_busy.get(fac.id, set())
        filtered_windows = {
            st_id: occ
            for st_id, occ in windows.items()
            if not any(sid in unavail for sid in occ)
            and any(not (set(occ) & ext_room_busy.get(r.id, set())) for r in eligible_rooms)
        }
        if len(filtered_windows) < off.sessions_per_week:
            unscheduled.append(UnscheduledSession(
                course_offering_id=off.id, course_code=off.course_code,
                reason=(
                    f"Only {len(filtered_windows)} valid consecutive slot windows available "
                    f"for faculty {fac.name} (considering unavailability and other published timetables), "
                    f"but {off.sessions_per_week} sessions/week required."
                ),
            ))
            continue

        valid_rooms_for_offering[off.id] = eligible_rooms
        valid_windows_for_offering[off.id] = filtered_windows

    if unscheduled:
        return ScheduleResponse(
            solver_status="INFEASIBLE",
            solve_time_seconds=round(time.perf_counter() - start_time, 3),
            unscheduled_sessions=unscheduled,
            warnings=["Pre-solve feasibility check failed. Resolve resource or availability bottlenecks."],
        )

    # =========================================================================
    # Build CP-SAT Model
    # =========================================================================
    model = cp_model.CpModel()

    # Decision variables: x[(offering_id, start_slot_id, room_id)] in {0, 1}
    x: Dict[Tuple[int, int, int], cp_model.IntVar] = {}

    faculty_slot_vars = defaultdict(list)
    room_slot_vars = defaultdict(list)
    room_all_vars = defaultdict(list)
    # Track offering occupancy per slot so we can handle parallel elective groups cleanly
    offering_slot_vars: Dict[Tuple[int, int], List[cp_model.IntVar]] = defaultdict(list)
    section_core_slot_vars = defaultdict(list)
    offering_day_vars = defaultdict(list)
    section_hard_slot_vars = defaultdict(list)

    for off in request.course_offerings:
        windows = valid_windows_for_offering[off.id]
        rooms = valid_rooms_for_offering[off.id]
        gid = offering_to_group.get(off.id)
        is_parallel_elective = (
            gid is not None and gid in groups_by_id and groups_by_id[gid].must_be_parallel
        )
        off_vars = []

        for st_id, occ_slots in windows.items():
            day = slots_by_id[st_id].day_of_week
            occ_set = set(occ_slots)
            for room in rooms:
                if occ_set & ext_room_busy.get(room.id, set()):
                    continue
                var = model.NewBoolVar(f"x_o{off.id}_s{st_id}_r{room.id}")
                x[(off.id, st_id, room.id)] = var
                off_vars.append(var)
                offering_day_vars[(off.id, day)].append(var)
                room_all_vars[room.id].append(var)

                for occ_sid in occ_slots:
                    faculty_slot_vars[(off.faculty_id, occ_sid)].append(var)
                    room_slot_vars[(room.id, occ_sid)].append(var)
                    offering_slot_vars[(off.id, occ_sid)].append(var)
                    if not is_parallel_elective:
                        section_core_slot_vars[(off.section_id, occ_sid)].append(var)
                    if off.difficulty_level >= 4 and not is_parallel_elective:
                        section_hard_slot_vars[(off.section_id, occ_sid)].append(var)

        # HARD CONSTRAINT 7: Exact sessions_per_week
        model.Add(sum(off_vars) == off.sessions_per_week)

    # HARD CONSTRAINT 1: No faculty overlap across every occupied slot
    for (_, _), vars_list in faculty_slot_vars.items():
        if len(vars_list) > 1:
            model.Add(sum(vars_list) <= 1)

    # HARD CONSTRAINT 2: No room overlap across every occupied slot
    for (_, _), vars_list in room_slot_vars.items():
        if len(vars_list) > 1:
            model.Add(sum(vars_list) <= 1)

    # HARD CONSTRAINT 11: Parallel Elective Groups synchronized + count as ONE section slot
    for g in request.elective_groups:
        valid_oids = [oid for oid in g.offering_ids if oid in offerings_by_id]
        if not valid_oids:
            continue
        if g.must_be_parallel:
            # Create a single boolean indicator g_active[(g.id, sid)] per teaching slot
            for ts in teaching_slots:
                g_var = model.NewBoolVar(f"eg_{g.id}_s{ts.id}")
                for oid in valid_oids:
                    o_vars = offering_slot_vars.get((oid, ts.id), [])
                    if o_vars:
                        model.Add(sum(o_vars) == g_var)
                    else:
                        model.Add(g_var == 0)
                # The entire parallel elective group counts as 1 slot for its section
                section_core_slot_vars[(g.section_id, ts.id)].append(g_var)
        else:
            # Non-parallel elective group: offerings in the group never overlap
            for ts in teaching_slots:
                pool_vars = []
                for oid in valid_oids:
                    pool_vars.extend(offering_slot_vars.get((oid, ts.id), []))
                if len(pool_vars) > 1:
                    model.Add(sum(pool_vars) <= 1)

    # HARD CONSTRAINT 3: No section overlap across every occupied slot
    for (_, _), vars_list in section_core_slot_vars.items():
        if len(vars_list) > 1:
            model.Add(sum(vars_list) <= 1)

    # HARD CONSTRAINT 12: Faculty total weekly occupied slots (incl. external published) <= max_weekly_hours
    faculty_total_slot_vars: Dict[int, List[cp_model.IntVar]] = defaultdict(list)
    for (fid, _), vars_list in faculty_slot_vars.items():
        faculty_total_slot_vars[fid].extend(vars_list)
    for fid, all_f_vars in faculty_total_slot_vars.items():
        fac = faculty_by_id.get(fid)
        if fac and all_f_vars:
            model.Add(sum(all_f_vars) + ext_fac_hours.get(fid, 0) <= fac.max_weekly_hours)

    # =========================================================================
    # SOFT CONSTRAINTS (Weighted Penalty Minimization)
    # =========================================================================
    penalties = []

    w_gaps = _get_weight(request, "MIN_STUDENT_GAPS", 12)
    w_overload = _get_weight(request, "MIN_FACULTY_OVERLOAD", 18)
    w_pref = _get_weight(request, "FACULTY_PREFERENCES", 35)
    w_spread = _get_weight(request, "EVEN_SUBJECT_SPREAD", 15)
    w_hard_consec = _get_weight(request, "AVOID_CONSECUTIVE_HARD", 8)
    w_room_util = _get_weight(request, "MAX_ROOM_UTILIZATION", 25)
    w_early_late = _get_weight(request, "AVOID_EARLY_LATE", 5)
    w_labs = _get_weight(request, "DISTRIBUTE_LABS", 10)

    # Room consolidation: minimize number of distinct rooms opened -> dramatically increases classroom utilization!
    if w_room_util > 0:
        for room in request.rooms:
            r_vars = room_all_vars.get(room.id, [])
            if r_vars:
                r_used = model.NewBoolVar(f"room_used_{room.id}")
                model.AddMaxEquality(r_used, r_vars)
                # Strong incentive to consolidate into fewer active rooms (weight * 4)
                penalties.append(r_used * (w_room_util * 4))

    slots_by_day: Dict[int, List] = defaultdict(list)
    for ts in teaching_slots:
        slots_by_day[ts.day_of_week].append(ts)
    for day in slots_by_day:
        slots_by_day[day].sort(key=lambda s: s.slot_index)

    # Soft 3, 6, 7, 8: Per-variable penalties
    for (off_id, st_id, room_id), var in x.items():
        off = offerings_by_id[off_id]
        fac = faculty_by_id[off.faculty_id]
        sec = sections_by_id[off.section_id]
        room = rooms_by_id[room_id]
        slot = slots_by_id[st_id]
        occ_slots = valid_windows_for_offering[off_id][st_id]

        # Soft 3: Strongly enforce faculty preferred slots (>85% satisfaction objective)
        if w_pref > 0:
            avoid_set = set(fac.avoid_slot_ids)
            pref_set = set(fac.preferred_slot_ids)
            non_pref_count = 0
            avoid_count = 0
            for sid in occ_slots:
                if sid in avoid_set:
                    avoid_count += 1
                elif pref_set and sid not in pref_set:
                    non_pref_count += 1
            if avoid_count > 0:
                penalties.append(var * (avoid_count * w_pref * 3))
            if non_pref_count > 0:
                penalties.append(var * (non_pref_count * w_pref * 2))

        # Soft 6: Tight capacity fit (avoid wasting huge halls on small sections)
        if w_room_util > 0:
            excess = max(0, room.capacity - sec.student_strength)
            if excess >= 10:
                penalties.append(var * min(w_room_util, (excess // 10) * 3))

        # Soft 7: Avoid late slots / Saturday
        if w_early_late > 0:
            if slot.day_of_week == 6 or slot.slot_index >= 7:
                penalties.append(var * w_early_late)

        # Soft 8: Prefer afternoon slots for labs
        if w_labs > 0 and off.session_type == "LAB":
            if slot.slot_index < 5:
                penalties.append(var * w_labs)

    # Soft 4: Even weekly subject spread (max 1 session of same offering per day)
    if w_spread > 0:
        for (off_id, day), d_vars in offering_day_vars.items():
            if len(d_vars) > 1:
                excess_day = model.NewIntVar(0, len(d_vars), f"spread_o{off_id}_d{day}")
                model.Add(excess_day >= sum(d_vars) - 1)
                penalties.append(excess_day * w_spread)

    # Soft 2: Minimize consecutive faculty teaching overload
    if w_overload > 0:
        for fac in request.faculty:
            max_c = fac.max_consecutive_hours
            for day, d_slots in slots_by_day.items():
                if len(d_slots) <= max_c:
                    continue
                for i in range(len(d_slots) - max_c):
                    window_sids = [d_slots[j].id for j in range(i, i + max_c + 1)]
                    window_vars = []
                    for sid in window_sids:
                        window_vars.extend(faculty_slot_vars.get((fac.id, sid), []))
                    if len(window_vars) > max_c:
                        ov = model.NewIntVar(0, len(window_vars), f"fac_ov_{fac.id}_{day}_{i}")
                        model.Add(ov >= sum(window_vars) - max_c)
                        penalties.append(ov * w_overload)

    # Soft 1: Minimize student gaps within same half-day
    if w_gaps > 0:
        for sec in request.sections:
            for day, d_slots in slots_by_day.items():
                if len(d_slots) < 3:
                    continue
                for i in range(len(d_slots) - 2):
                    s0, s1, s2 = d_slots[i], d_slots[i + 1], d_slots[i + 2]
                    if s1.slot_index != s0.slot_index + 1 or s2.slot_index != s1.slot_index + 1:
                        continue
                    v0 = section_core_slot_vars.get((sec.id, s0.id), [])
                    v1 = section_core_slot_vars.get((sec.id, s1.id), [])
                    v2 = section_core_slot_vars.get((sec.id, s2.id), [])
                    if v0 and v2:
                        gap = model.NewBoolVar(f"gap_sec{sec.id}_d{day}_i{i}")
                        b0 = sum(v0)
                        b1 = sum(v1) if v1 else 0
                        b2 = sum(v2)
                        model.Add(gap >= b0 + b2 - b1 - 1)
                        penalties.append(gap * w_gaps)

    # Soft 5: Avoid consecutive difficult subjects (difficulty >= 4)
    if w_hard_consec > 0:
        for sec in request.sections:
            for day, d_slots in slots_by_day.items():
                for i in range(len(d_slots) - 1):
                    s0, s1 = d_slots[i], d_slots[i + 1]
                    if s1.slot_index != s0.slot_index + 1:
                        continue
                    h0 = section_hard_slot_vars.get((sec.id, s0.id), [])
                    h1 = section_hard_slot_vars.get((sec.id, s1.id), [])
                    if h0 and h1:
                        hc = model.NewBoolVar(f"hard_consec_sec{sec.id}_d{day}_i{i}")
                        model.Add(hc >= sum(h0) + sum(h1) - 1)
                        penalties.append(hc * w_hard_consec)

    if penalties:
        model.Minimize(sum(penalties))

    # =========================================================================
    # Solve
    # =========================================================================
    solver = cp_model.CpSolver()
    solver.parameters.max_time_in_seconds = float(max(5, request.time_limit_seconds))
    solver.parameters.num_search_workers = 4

    solve_start = time.perf_counter()
    status = solver.Solve(model)
    solver_wall_time = round(solver.WallTime(), 3)
    status_name = solver.StatusName(status)
    elapsed = round(time.perf_counter() - start_time, 3)

    if status not in (cp_model.OPTIMAL, cp_model.FEASIBLE):
        return ScheduleResponse(
            solver_status=status_name,
            solve_time_seconds=elapsed,
            faculty_preference_satisfaction_pct=0.0,
            statistics={
                "solver_wall_time_seconds": solver_wall_time,
                "branches": float(solver.NumBranches()),
                "conflicts": float(solver.NumConflicts()),
            },
            warnings=[
                f"CP-SAT solver finished with status {status_name}. "
                "Consider increasing time_limit_seconds, relaxing faculty unavailability, adding rooms, or increasing time slots."
            ],
        )

    entries: List[ScheduledEntryOutput] = []
    for (off_id, st_id, room_id), var in x.items():
        if solver.Value(var) == 1:
            off = offerings_by_id[off_id]
            occ = valid_windows_for_offering[off_id][st_id]
            entries.append(ScheduledEntryOutput(
                course_offering_id=off_id,
                room_id=room_id,
                start_time_slot_id=st_id,
                occupied_time_slot_ids=occ,
                duration_slots=off.duration_slots,
                faculty_id=off.faculty_id,
                section_id=off.section_id,
                elective_group_id=offering_to_group.get(off_id),
            ))

    conflicts = validate_schedule(request, entries)
    metrics = compute_metrics(request, entries)

    obj_val = float(solver.ObjectiveValue()) if penalties else 0.0
    best_bound = float(solver.BestObjectiveBound()) if penalties else 0.0
    if status == cp_model.OPTIMAL:
        optimality_gap_pct = 0.0
    elif obj_val > 0.0:
        optimality_gap_pct = round(max(0.0, (obj_val - best_bound) / abs(obj_val)) * 100.0, 2)
    else:
        optimality_gap_pct = 0.0

    warnings = []
    if status == cp_model.FEASIBLE:
        warnings.append(
            f"Time limit ({request.time_limit_seconds}s) reached before proving global optimality; "
            f"best objective={obj_val:.1f}, lower bound={best_bound:.1f} (gap={optimality_gap_pct:.2f}%)."
        )

    return ScheduleResponse(
        solver_status=status_name,
        objective_score=obj_val,
        solve_time_seconds=elapsed,
        conflict_count=len(conflicts),
        conflicts=conflicts,
        entries=entries,
        room_utilization_pct=metrics["room_utilization_pct"],
        active_room_utilization_pct=metrics["active_room_utilization_pct"],
        active_rooms_used=int(metrics["active_rooms_used"]),
        faculty_utilization_pct=metrics["faculty_utilization_pct"],
        faculty_preference_satisfaction_pct=metrics["faculty_preference_satisfaction_pct"],
        warnings=warnings,
        statistics={
            "total_entries": float(len(entries)),
            "total_occupied_slots": metrics["total_occupied_slots"],
            "active_rooms_used": metrics["active_rooms_used"],
            "avg_seat_fill_pct": metrics["avg_seat_fill_pct"],
            "solver_wall_time_seconds": solver_wall_time,
            "best_objective_bound": best_bound,
            "optimality_gap_pct": optimality_gap_pct,
            "branches": float(solver.NumBranches()),
            "conflicts": float(solver.NumConflicts()),
        },
    )

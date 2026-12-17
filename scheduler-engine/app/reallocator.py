import time
from collections import defaultdict
from typing import Dict, List, Optional, Set, Tuple

from .models import (
    ReallocationRequest,
    ReallocationResponse,
    AffectedEntryReallocation,
    ReallocationCandidate,
    PlannedReplacement,
    UnresolvedEntry,
    ScheduledEntryOutput,
)
from .solver import build_valid_start_windows


DAY_NAMES = {1: "Mon", 2: "Tue", 3: "Wed", 4: "Thu", 5: "Fri", 6: "Sat"}


def _needed_capacity(entry: ScheduledEntryOutput, sections_by_id: Dict, groups_by_id: Dict) -> int:
    sec = sections_by_id.get(entry.section_id)
    needed_cap = sec.student_strength if sec else 0
    if entry.elective_group_id and entry.elective_group_id in groups_by_id:
        g = groups_by_id[entry.elective_group_id]
        if g.must_be_parallel:
            n_opts = max(1, len(g.offering_ids))
            needed_cap = max(1, (needed_cap + n_opts - 1) // n_opts)
    return needed_cap


def _build_candidates_for_entry(
    req: ReallocationRequest,
    entry: ScheduledEntryOutput,
    blocked_slots: Set[int],
    faculty_busy: Dict[int, Set[int]],
    faculty_load: Dict[int, int],
    room_busy: Dict[int, Set[int]],
    section_busy: Dict[int, Set[int]],
    slots_by_id: Dict,
    rooms_by_id: Dict,
    sections_by_id: Dict,
    faculty_by_id: Dict,
    offerings_by_id: Dict,
    groups_by_id: Dict,
) -> List[ReallocationCandidate]:
    ctx = req.schedule_context
    off = offerings_by_id.get(entry.course_offering_id)
    if not off:
        return []
    orig_fac = faculty_by_id.get(entry.faculty_id)
    orig_room = rooms_by_id.get(entry.room_id)
    occ_set = set(entry.occupied_time_slot_ids)
    needed_cap = _needed_capacity(entry, sections_by_id, groups_by_id)

    candidates: List[ReallocationCandidate] = []

    # -------------------------------------------------------------------------
    # Strategy A: Qualified Substitute Faculty (for FACULTY_LEAVE)
    # Strictly requires off.course_id in cand_fac.qualified_course_ids
    # -------------------------------------------------------------------------
    if req.disruption_type == "FACULTY_LEAVE":
        for cand_fac in ctx.faculty:
            if cand_fac.id == entry.faculty_id:
                continue
            if off.course_id not in cand_fac.qualified_course_ids:
                continue
            if occ_set & faculty_busy[cand_fac.id]:
                continue
            if occ_set & set(cand_fac.unavailable_slot_ids):
                continue
            if faculty_load[cand_fac.id] + entry.duration_slots > cand_fac.max_weekly_hours:
                continue

            score = 80.0
            reasons = ["Qualified for course"]
            if orig_fac and cand_fac.department_id == orig_fac.department_id:
                score += 10.0
                reasons.append("Same department")
            else:
                reasons.append("Cross-dept qualified")

            if occ_set & set(cand_fac.preferred_slot_ids):
                score += 7.0
                reasons.append("Matches preferred hours")
            if occ_set & set(cand_fac.avoid_slot_ids):
                score -= 15.0
                reasons.append("In avoided slot")

            spare_hours = cand_fac.max_weekly_hours - faculty_load[cand_fac.id]
            score += min(3.0, spare_hours * 0.3)
            reasons.append(f"Current load {faculty_load[cand_fac.id]}/{cand_fac.max_weekly_hours}h")

            candidates.append(ReallocationCandidate(
                strategy="SUBSTITUTE_FACULTY",
                score=round(min(100.0, max(0.0, score)), 1),
                substitute_faculty_id=cand_fac.id,
                substitute_faculty_name=cand_fac.name,
                alternate_room_id=entry.room_id,
                alternate_room_number=orig_room.room_number if orig_room else None,
                new_start_slot_id=entry.start_time_slot_id,
                new_occupied_slot_ids=list(entry.occupied_time_slot_ids),
                explanation=" · ".join(reasons),
            ))

    # -------------------------------------------------------------------------
    # Strategy B: Alternate Room (for ROOM_UNAVAILABLE / SPECIAL_EVENT)
    # -------------------------------------------------------------------------
    if req.disruption_type in ("ROOM_UNAVAILABLE", "SPECIAL_EVENT"):
        req_feats = set(off.required_feature_ids)
        for cand_room in ctx.rooms:
            if cand_room.id == entry.room_id:
                continue
            if not cand_room.is_available:
                continue
            if cand_room.room_type != off.required_room_type:
                continue
            if cand_room.capacity < needed_cap:
                continue
            if not req_feats.issubset(set(cand_room.feature_ids)):
                continue
            if occ_set & room_busy[cand_room.id]:
                continue

            excess = cand_room.capacity - needed_cap
            fit_score = max(10.0, 60.0 - excess * 0.6)
            bldg_bonus = 25.0 if (orig_room and cand_room.building == orig_room.building) else 10.0
            score = round(min(100.0, fit_score + bldg_bonus + 15.0), 1)
            candidates.append(ReallocationCandidate(
                strategy="ALTERNATE_ROOM",
                score=score,
                substitute_faculty_id=entry.faculty_id,
                substitute_faculty_name=orig_fac.name if orig_fac else None,
                alternate_room_id=cand_room.id,
                alternate_room_number=cand_room.room_number,
                new_start_slot_id=entry.start_time_slot_id,
                new_occupied_slot_ids=list(entry.occupied_time_slot_ids),
                explanation=(
                    f"Free {cand_room.room_type} in {cand_room.building} "
                    f"(cap {cand_room.capacity} for {needed_cap} students, all features matched)"
                ),
            ))

    # -------------------------------------------------------------------------
    # Strategy C: Zero-Disruption Slot Reschedule (Fallback / Alternative)
    # - Only for non-parallel core offerings so elective sync stays intact.
    # - For FACULTY_LEAVE, only valid when leave is scoped to specific slots/day
    #   (blocked_slots non-empty); if faculty is away all week, moving to another
    #   slot with the same absent teacher is invalid.
    # -------------------------------------------------------------------------
    can_reschedule_same_teacher = (
        entry.elective_group_id is None
        and (req.disruption_type != "FACULTY_LEAVE" or bool(blocked_slots))
    )
    if can_reschedule_same_teacher:
        windows = build_valid_start_windows(ctx.time_slots, entry.duration_slots)
        req_feats = set(off.required_feature_ids)
        fac_unavail = set(orig_fac.unavailable_slot_ids) if orig_fac else set()

        reschedule_count = 0
        for st_id, cand_occ in windows.items():
            cand_occ_set = set(cand_occ)
            if cand_occ_set == occ_set:
                continue
            if cand_occ_set & blocked_slots:
                continue
            if cand_occ_set & faculty_busy[entry.faculty_id]:
                continue
            if cand_occ_set & fac_unavail:
                continue
            if cand_occ_set & section_busy[entry.section_id]:
                continue

            best_room = None
            for r in ctx.rooms:
                if (
                    r.is_available
                    and r.room_type == off.required_room_type
                    and r.capacity >= needed_cap
                    and req_feats.issubset(set(r.feature_ids))
                    and not (cand_occ_set & room_busy[r.id])
                    and not (req.disruption_type == "ROOM_UNAVAILABLE" and r.id == req.affected_room_id)
                ):
                    if best_room is None or r.capacity < best_room.capacity:
                        best_room = r

            if best_room is not None:
                slot_obj = slots_by_id[st_id]
                pref_bonus = 15.0 if (orig_fac and (cand_occ_set & set(orig_fac.preferred_slot_ids))) else 0.0
                score = round(min(75.0, 60.0 + pref_bonus), 1)
                candidates.append(ReallocationCandidate(
                    strategy="RESCHEDULE_SLOT",
                    score=score,
                    substitute_faculty_id=entry.faculty_id,
                    substitute_faculty_name=orig_fac.name if orig_fac else None,
                    alternate_room_id=best_room.id,
                    alternate_room_number=best_room.room_number,
                    new_start_slot_id=st_id,
                    new_occupied_slot_ids=list(cand_occ),
                    explanation=(
                        f"Zero-disruption move to {DAY_NAMES.get(slot_obj.day_of_week, '')} "
                        f"{slot_obj.start_time[:5]} in {best_room.room_number}"
                    ),
                ))
                reschedule_count += 1
                if reschedule_count >= 3:
                    break

    candidates.sort(key=lambda c: (-c.score, c.strategy, c.substitute_faculty_id or 0, c.alternate_room_id or 0, c.new_start_slot_id or 0))
    return candidates


def _unresolved_reason(
    req: ReallocationRequest,
    entry: ScheduledEntryOutput,
    off,
    ctx,
    needed_cap: int,
) -> str:
    if req.disruption_type == "FACULTY_LEAVE":
        qualified_peers = [
            f for f in ctx.faculty
            if f.id != entry.faculty_id and off.course_id in f.qualified_course_ids
        ]
        if not qualified_peers:
            return f"No other faculty member is qualified to teach {off.course_code}."
        return (
            f"All {len(qualified_peers)} qualified substitute(s) for {off.course_code} are busy, "
            f"unavailable, booked in another published timetable, or at max_weekly_hours."
        )
    if req.disruption_type == "ROOM_UNAVAILABLE":
        return (
            f"No available {off.required_room_type} with capacity >= {needed_cap} and required features "
            f"is free at this slot (including bookings in other published timetables)."
        )
    return "No clash-free substitute, alternate room, or reschedule slot is available."


def recommend_reallocations(req: ReallocationRequest) -> ReallocationResponse:
    """
    Dynamic Reallocation Module (< 10 seconds SLA).
    - Checks occupancy against both current timetable entries AND other published
      timetables in the same semester (schedule_context.external_bookings).
    - Offers ONLY substitutes explicitly qualified for the course.
    - Produces both per-entry ranked recommendations AND a coordinated clash-free
      batch recovery plan (`planned_replacements` + `unresolved_entries`) across
      every affected class so replacements never clash with each other.
    """
    t0 = time.perf_counter()
    ctx = req.schedule_context

    slots_by_id = {s.id: s for s in ctx.time_slots}
    rooms_by_id = {r.id: r for r in ctx.rooms}
    sections_by_id = {s.id: s for s in ctx.sections}
    faculty_by_id = {f.id: f for f in ctx.faculty}
    offerings_by_id = {o.id: o for o in ctx.course_offerings}
    groups_by_id = {g.id: g for g in ctx.elective_groups}

    # Build base occupancy maps from live schedule + external published timetables in the same semester
    base_faculty_busy: Dict[int, Set[int]] = defaultdict(set)
    base_faculty_load: Dict[int, int] = defaultdict(int)
    base_room_busy: Dict[int, Set[int]] = defaultdict(set)
    base_section_busy: Dict[int, Set[int]] = defaultdict(set)

    for b in ctx.external_bookings:
        base_faculty_busy[b.faculty_id].add(b.time_slot_id)
        base_faculty_load[b.faculty_id] += 1
        base_room_busy[b.room_id].add(b.time_slot_id)

    for e in req.current_entries:
        for sid in e.occupied_time_slot_ids:
            base_faculty_busy[e.faculty_id].add(sid)
            base_faculty_load[e.faculty_id] += 1
            base_room_busy[e.room_id].add(sid)
            base_section_busy[e.section_id].add(sid)

    blocked_slots = set(req.affected_slot_ids)
    if req.affected_day_of_week is not None:
        for s in ctx.time_slots:
            if s.day_of_week == req.affected_day_of_week:
                blocked_slots.add(s.id)

    # Identify affected entries deterministically
    affected_entries: List[ScheduledEntryOutput] = []
    for e in req.current_entries:
        occ = set(e.occupied_time_slot_ids)
        slot_matches = (not blocked_slots) or bool(occ & blocked_slots)

        if req.disruption_type == "FACULTY_LEAVE":
            if req.affected_faculty_id == e.faculty_id and slot_matches:
                affected_entries.append(e)
        elif req.disruption_type == "ROOM_UNAVAILABLE":
            if req.affected_room_id == e.room_id and slot_matches:
                affected_entries.append(e)
        elif req.disruption_type == "SPECIAL_EVENT":
            room_match = (req.affected_room_id is None) or (req.affected_room_id == e.room_id)
            if room_match and slot_matches:
                affected_entries.append(e)

    affected_entries.sort(key=lambda e: (e.start_time_slot_id, e.entry_id or 0, e.course_offering_id))

    # 1. Per-entry ranked candidates against current snapshot (for interactive single-entry picker)
    recommendations: List[AffectedEntryReallocation] = []
    initial_cand_counts: Dict[Tuple[Optional[int], int, int], int] = {}

    for entry in affected_entries:
        off = offerings_by_id.get(entry.course_offering_id)
        if not off:
            continue
        sec = sections_by_id.get(entry.section_id)
        orig_fac = faculty_by_id.get(entry.faculty_id)
        orig_room = rooms_by_id.get(entry.room_id)
        st_slot = slots_by_id.get(entry.start_time_slot_id)

        cands = _build_candidates_for_entry(
            req, entry, blocked_slots,
            base_faculty_busy, base_faculty_load, base_room_busy, base_section_busy,
            slots_by_id, rooms_by_id, sections_by_id, faculty_by_id, offerings_by_id, groups_by_id,
        )
        initial_cand_counts[(entry.entry_id, entry.course_offering_id, entry.start_time_slot_id)] = len(cands)

        slot_label = (
            f"{DAY_NAMES.get(st_slot.day_of_week, '')} {st_slot.start_time[:5]}–{st_slot.end_time[:5]}"
            if st_slot else str(entry.start_time_slot_id)
        )
        recommendations.append(AffectedEntryReallocation(
            entry_id=entry.entry_id,
            course_offering_id=entry.course_offering_id,
            course_code=off.course_code,
            section_name=sec.name if sec else str(entry.section_id),
            current_faculty_name=orig_fac.name if orig_fac else str(entry.faculty_id),
            current_room_number=orig_room.room_number if orig_room else str(entry.room_id),
            current_slot_label=slot_label,
            candidates=cands[:5],
        ))

    # 2. Coordinated clash-free batch recovery across EVERY affected class
    # Order most-constrained classes first so scarce substitutes/rooms aren't wasted
    work_faculty_busy: Dict[int, Set[int]] = defaultdict(set, {k: set(v) for k, v in base_faculty_busy.items()})
    work_faculty_load: Dict[int, int] = defaultdict(int, dict(base_faculty_load))
    work_room_busy: Dict[int, Set[int]] = defaultdict(set, {k: set(v) for k, v in base_room_busy.items()})
    work_section_busy: Dict[int, Set[int]] = defaultdict(set, {k: set(v) for k, v in base_section_busy.items()})

    ordered_for_batch = sorted(
        affected_entries,
        key=lambda e: (
            initial_cand_counts.get((e.entry_id, e.course_offering_id, e.start_time_slot_id), 0),
            e.start_time_slot_id,
            e.entry_id or 0,
            e.course_offering_id,
        ),
    )

    planned_replacements: List[PlannedReplacement] = []
    unresolved_entries: List[UnresolvedEntry] = []

    for entry in ordered_for_batch:
        off = offerings_by_id.get(entry.course_offering_id)
        if not off:
            continue
        sec = sections_by_id.get(entry.section_id)
        st_slot = slots_by_id.get(entry.start_time_slot_id)
        slot_label = (
            f"{DAY_NAMES.get(st_slot.day_of_week, '')} {st_slot.start_time[:5]}–{st_slot.end_time[:5]}"
            if st_slot else str(entry.start_time_slot_id)
        )
        needed_cap = _needed_capacity(entry, sections_by_id, groups_by_id)

        live_cands = _build_candidates_for_entry(
            req, entry, blocked_slots,
            work_faculty_busy, work_faculty_load, work_room_busy, work_section_busy,
            slots_by_id, rooms_by_id, sections_by_id, faculty_by_id, offerings_by_id, groups_by_id,
        )

        if not live_cands:
            unresolved_entries.append(UnresolvedEntry(
                entry_id=entry.entry_id,
                course_offering_id=entry.course_offering_id,
                course_code=off.course_code,
                section_name=sec.name if sec else str(entry.section_id),
                current_slot_label=slot_label,
                reason=_unresolved_reason(req, entry, off, ctx, needed_cap),
            ))
            continue

        chosen = live_cands[0]
        new_fac_id = chosen.substitute_faculty_id if chosen.substitute_faculty_id is not None else entry.faculty_id
        new_room_id = chosen.alternate_room_id if chosen.alternate_room_id is not None else entry.room_id
        new_occ = list(chosen.new_occupied_slot_ids) if chosen.new_occupied_slot_ids else list(entry.occupied_time_slot_ids)
        new_start = chosen.new_start_slot_id if chosen.new_start_slot_id is not None else entry.start_time_slot_id

        # Update working occupancy maps atomically so subsequent replacements cannot clash
        for old_sid in entry.occupied_time_slot_ids:
            work_faculty_busy[entry.faculty_id].discard(old_sid)
            work_faculty_load[entry.faculty_id] = max(0, work_faculty_load[entry.faculty_id] - 1)
            work_room_busy[entry.room_id].discard(old_sid)
            work_section_busy[entry.section_id].discard(old_sid)

        for new_sid in new_occ:
            work_faculty_busy[new_fac_id].add(new_sid)
            work_faculty_load[new_fac_id] += 1
            work_room_busy[new_room_id].add(new_sid)
            work_section_busy[entry.section_id].add(new_sid)

        planned_replacements.append(PlannedReplacement(
            entry_id=entry.entry_id,
            course_offering_id=entry.course_offering_id,
            course_code=off.course_code,
            section_name=sec.name if sec else str(entry.section_id),
            current_slot_label=slot_label,
            expected_faculty_id=entry.faculty_id,
            expected_room_id=entry.room_id,
            expected_start_slot_id=entry.start_time_slot_id,
            expected_occupied_slot_ids=list(entry.occupied_time_slot_ids),
            strategy=chosen.strategy,
            score=chosen.score,
            substitute_faculty_id=new_fac_id,
            substitute_faculty_name=chosen.substitute_faculty_name,
            alternate_room_id=new_room_id,
            alternate_room_number=chosen.alternate_room_number,
            new_start_slot_id=new_start,
            new_occupied_slot_ids=new_occ,
            explanation=chosen.explanation,
        ))

    # Keep deterministic presentation order by time slot
    planned_replacements.sort(key=lambda p: (p.expected_start_slot_id, p.entry_id or 0, p.course_offering_id))
    unresolved_entries.sort(key=lambda u: (u.entry_id or 0, u.course_offering_id))

    fully_resolvable = (len(unresolved_entries) == 0)
    elapsed_ms = round((time.perf_counter() - t0) * 1000.0, 2)
    return ReallocationResponse(
        disruption_type=req.disruption_type,
        response_time_ms=elapsed_ms,
        sla_under_10s_met=elapsed_ms < 10000.0,
        affected_count=len(recommendations),
        fully_resolvable=fully_resolvable,
        recommendations=recommendations,
        planned_replacements=planned_replacements,
        unresolved_entries=unresolved_entries,
    )

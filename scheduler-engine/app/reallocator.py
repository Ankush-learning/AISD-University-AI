import time
from collections import defaultdict
from typing import Dict, List, Set, Tuple

from .models import (
    ReallocationRequest,
    ReallocationResponse,
    AffectedEntryReallocation,
    ReallocationCandidate,
    ScheduledEntryOutput,
)
from .solver import build_valid_start_windows


DAY_NAMES = {1: "Mon", 2: "Tue", 3: "Wed", 4: "Thu", 5: "Fri", 6: "Sat"}


def recommend_reallocations(req: ReallocationRequest) -> ReallocationResponse:
    """
    Dynamic Reallocation Module (< 10 seconds SLA).
    Automatically recommends ranked substitute faculty, alternate rooms,
    or zero-disruption slot moves when sudden leave, room outage, or special events occur.
    """
    t0 = time.perf_counter()
    ctx = req.schedule_context

    slots_by_id = {s.id: s for s in ctx.time_slots}
    rooms_by_id = {r.id: r for r in ctx.rooms}
    sections_by_id = {s.id: s for s in ctx.sections}
    faculty_by_id = {f.id: f for f in ctx.faculty}
    offerings_by_id = {o.id: o for o in ctx.course_offerings}
    groups_by_id = {g.id: g for g in ctx.elective_groups}

    # Build fast occupancy lookup maps from the live schedule
    faculty_busy: Dict[int, Set[int]] = defaultdict(set)
    faculty_load: Dict[int, int] = defaultdict(int)
    room_busy: Dict[int, Set[int]] = defaultdict(set)
    section_busy: Dict[int, Set[int]] = defaultdict(set)

    for e in req.current_entries:
        for sid in e.occupied_time_slot_ids:
            faculty_busy[e.faculty_id].add(sid)
            faculty_load[e.faculty_id] += 1
            room_busy[e.room_id].add(sid)
            section_busy[e.section_id].add(sid)

    blocked_slots = set(req.affected_slot_ids)
    if req.affected_day_of_week is not None:
        for s in ctx.time_slots:
            if s.day_of_week == req.affected_day_of_week:
                blocked_slots.add(s.id)

    # Identify affected entries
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

    recommendations: List[AffectedEntryReallocation] = []
    fully_resolvable = True

    for entry in affected_entries:
        off = offerings_by_id.get(entry.course_offering_id)
        if not off:
            continue
        sec = sections_by_id.get(entry.section_id)
        orig_fac = faculty_by_id.get(entry.faculty_id)
        orig_room = rooms_by_id.get(entry.room_id)
        st_slot = slots_by_id.get(entry.start_time_slot_id)
        occ_set = set(entry.occupied_time_slot_ids)

        needed_cap = sec.student_strength if sec else 0
        if entry.elective_group_id and entry.elective_group_id in groups_by_id:
            g = groups_by_id[entry.elective_group_id]
            if g.must_be_parallel:
                n_opts = max(1, len(g.offering_ids))
                needed_cap = max(1, (needed_cap + n_opts - 1) // n_opts)

        candidates: List[ReallocationCandidate] = []

        # ---------------------------------------------------------------------
        # Strategy A: Substitute Faculty (for FACULTY_LEAVE)
        # ---------------------------------------------------------------------
        if req.disruption_type == "FACULTY_LEAVE":
            for cand_fac in ctx.faculty:
                if cand_fac.id == entry.faculty_id:
                    continue
                if occ_set & faculty_busy[cand_fac.id]:
                    continue
                if occ_set & set(cand_fac.unavailable_slot_ids):
                    continue
                if faculty_load[cand_fac.id] + entry.duration_slots > cand_fac.max_weekly_hours:
                    continue

                score = 40.0
                reasons = []
                if off.course_id in cand_fac.qualified_course_ids:
                    score += 40.0
                    reasons.append("Qualified for course")
                if orig_fac and cand_fac.department_id == orig_fac.department_id:
                    score += 15.0
                    reasons.append("Same department")
                elif off.course_id in cand_fac.qualified_course_ids:
                    reasons.append("Cross-dept qualified")

                if occ_set & set(cand_fac.preferred_slot_ids):
                    score += 10.0
                    reasons.append("Matches preferred hours")
                if occ_set & set(cand_fac.avoid_slot_ids):
                    score -= 15.0
                    reasons.append("In avoided slot")

                spare_hours = cand_fac.max_weekly_hours - faculty_load[cand_fac.id]
                score += min(10.0, spare_hours * 0.8)
                reasons.append(f"Current load {faculty_load[cand_fac.id]}/{cand_fac.max_weekly_hours}h")

                candidates.append(ReallocationCandidate(
                    strategy="SUBSTITUTE_FACULTY",
                    score=round(min(100.0, max(0.0, score)), 1),
                    substitute_faculty_id=cand_fac.id,
                    substitute_faculty_name=cand_fac.name,
                    alternate_room_id=entry.room_id,
                    alternate_room_number=orig_room.room_number if orig_room else None,
                    new_start_slot_id=entry.start_time_slot_id,
                    new_occupied_slot_ids=entry.occupied_time_slot_ids,
                    explanation=" · ".join(reasons),
                ))

        # ---------------------------------------------------------------------
        # Strategy B: Alternate Room (for ROOM_UNAVAILABLE / SPECIAL_EVENT)
        # ---------------------------------------------------------------------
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
                    new_occupied_slot_ids=entry.occupied_time_slot_ids,
                    explanation=(
                        f"Free {cand_room.room_type} in {cand_room.building} "
                        f"(cap {cand_room.capacity} for {needed_cap} students, all features matched)"
                    ),
                ))

        # ---------------------------------------------------------------------
        # Strategy C: Zero-Disruption Slot Reschedule (Fallback / Alternative)
        # Only for non-parallel core offerings so elective sync stays intact
        # ---------------------------------------------------------------------
        if entry.elective_group_id is None:
            windows = build_valid_start_windows(ctx.time_slots, entry.duration_slots)
            req_feats = set(off.required_feature_ids)
            fac_unavail = set(orig_fac.unavailable_slot_ids) if orig_fac else set()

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

                # Find best free room at this alternate slot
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
                    score = round(min(90.0, 62.0 + pref_bonus), 1)
                    candidates.append(ReallocationCandidate(
                        strategy="RESCHEDULE_SLOT",
                        score=score,
                        substitute_faculty_id=entry.faculty_id,
                        substitute_faculty_name=orig_fac.name if orig_fac else None,
                        alternate_room_id=best_room.id,
                        alternate_room_number=best_room.room_number,
                        new_start_slot_id=st_id,
                        new_occupied_slot_ids=cand_occ,
                        explanation=(
                            f"Zero-disruption move to {DAY_NAMES.get(slot_obj.day_of_week, '')} "
                            f"{slot_obj.start_time[:5]} in {best_room.room_number}"
                        ),
                    ))
                    if len([c for c in candidates if c.strategy == "RESCHEDULE_SLOT"]) >= 3:
                        break

        candidates.sort(key=lambda c: c.score, reverse=True)
        top_candidates = candidates[:5]
        if not top_candidates:
            fully_resolvable = False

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
            candidates=top_candidates,
        ))

    elapsed_ms = round((time.perf_counter() - t0) * 1000.0, 2)
    return ReallocationResponse(
        disruption_type=req.disruption_type,
        response_time_ms=elapsed_ms,
        sla_under_10s_met=elapsed_ms < 10000.0,
        affected_count=len(recommendations),
        fully_resolvable=fully_resolvable,
        recommendations=recommendations,
    )

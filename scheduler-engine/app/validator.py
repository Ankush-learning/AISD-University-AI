from collections import defaultdict
from typing import List, Dict, Set, Tuple
from .models import ScheduleRequest, ScheduledEntryOutput, ConflictDetail


def validate_schedule(
    request: ScheduleRequest,
    entries: List[ScheduledEntryOutput]
) -> List[ConflictDetail]:
    """
    Independent post-solve conflict validator.
    Verifies all 11 hard constraints (including parallel & non-parallel elective groups)
    across every occupied slot.
    """
    conflicts: List[ConflictDetail] = []

    slots_by_id = {s.id: s for s in request.time_slots}
    rooms_by_id = {r.id: r for r in request.rooms}
    sections_by_id = {s.id: s for s in request.sections}
    faculty_by_id = {f.id: f for f in request.faculty}
    offerings_by_id = {o.id: o for o in request.course_offerings}
    groups_by_id = {g.id: g for g in request.elective_groups}

    offering_to_group: Dict[int, int] = {}
    for g in request.elective_groups:
        for oid in g.offering_ids:
            offering_to_group[oid] = g.id
    for o in request.course_offerings:
        if o.elective_group_id is not None:
            offering_to_group[o.id] = o.elective_group_id

    faculty_slot_map: Dict[Tuple[int, int], int] = {}
    faculty_weekly_hours: Dict[int, int] = defaultdict(int)
    room_slot_map: Dict[Tuple[int, int], int] = {}
    ext_fac_slots: Dict[Tuple[int, int], str] = {}
    ext_room_slots: Dict[Tuple[int, int], str] = {}
    ext_fac_hours: Dict[int, int] = defaultdict(int)
    for b in request.external_bookings:
        tt_label = b.timetable_name or f"Timetable #{b.timetable_id}"
        ext_fac_slots[(b.faculty_id, b.time_slot_id)] = tt_label
        ext_room_slots[(b.room_id, b.time_slot_id)] = tt_label
        ext_fac_hours[b.faculty_id] += 1
    # For section slots, store list of (offering_id, group_id_or_None)
    section_slot_entries: Dict[Tuple[int, int], List[Tuple[int, int | None]]] = defaultdict(list)
    offering_session_counts: Dict[int, int] = {o.id: 0 for o in request.course_offerings}
    offering_occupied_slots: Dict[int, Set[int]] = defaultdict(set)

    for entry in entries:
        offering = offerings_by_id.get(entry.course_offering_id)
        if not offering:
            conflicts.append(ConflictDetail(
                conflict_type="INVALID_OFFERING",
                message=f"Unknown course_offering_id {entry.course_offering_id}",
                course_offering_id=entry.course_offering_id,
            ))
            continue

        offering_session_counts[offering.id] += 1
        gid = offering_to_group.get(offering.id)
        room = rooms_by_id.get(entry.room_id)
        section = sections_by_id.get(offering.section_id)
        fac = faculty_by_id.get(entry.faculty_id)

        # 4. Room capacity & availability
        if not room or not room.is_available:
            conflicts.append(ConflictDetail(
                conflict_type="ROOM_UNAVAILABLE",
                message=f"Room {entry.room_id} is unavailable for offering {offering.course_code}",
                course_offering_id=offering.id,
            ))
        else:
            # For parallel elective groups, students split across the basket,
            # otherwise full section strength must fit.
            needed_cap = section.student_strength if section else 0
            if gid and gid in groups_by_id and groups_by_id[gid].must_be_parallel:
                n_opts = max(1, len(groups_by_id[gid].offering_ids))
                needed_cap = max(1, (needed_cap + n_opts - 1) // n_opts)
            if section and room.capacity < needed_cap:
                conflicts.append(ConflictDetail(
                    conflict_type="ROOM_CAPACITY",
                    message=f"Room {room.room_number} capacity ({room.capacity}) < required ({needed_cap}) for {section.name}",
                    course_offering_id=offering.id,
                ))
            # 6. Lab / Room type match
            if room.room_type != offering.required_room_type:
                conflicts.append(ConflictDetail(
                    conflict_type="ROOM_TYPE_MISMATCH",
                    message=f"Offering {offering.course_code} requires {offering.required_room_type} but got {room.room_type}",
                    course_offering_id=offering.id,
                ))
            # 10. Required room features
            room_feats: Set[int] = set(room.feature_ids)
            req_feats: Set[int] = set(offering.required_feature_ids)
            if not req_feats.issubset(room_feats):
                conflicts.append(ConflictDetail(
                    conflict_type="MISSING_ROOM_FEATURES",
                    message=f"Room {room.room_number} missing required features {req_feats - room_feats} for {offering.course_code}",
                    course_offering_id=offering.id,
                ))

        # 8. Consecutive slots & 9. No breaks
        if len(entry.occupied_time_slot_ids) != offering.duration_slots:
            conflicts.append(ConflictDetail(
                conflict_type="DURATION_MISMATCH",
                message=f"Offering {offering.course_code} expects {offering.duration_slots} slots, got {len(entry.occupied_time_slot_ids)}",
                course_offering_id=offering.id,
            ))

        prev_slot = None
        for sid in entry.occupied_time_slot_ids:
            offering_occupied_slots[offering.id].add(sid)
            slot = slots_by_id.get(sid)
            if not slot:
                conflicts.append(ConflictDetail(
                    conflict_type="INVALID_SLOT",
                    message=f"Unknown time_slot_id {sid}",
                    time_slot_id=sid,
                    course_offering_id=offering.id,
                ))
                continue
            if slot.is_break:
                conflicts.append(ConflictDetail(
                    conflict_type="BREAK_VIOLATION",
                    message=f"Offering {offering.course_code} scheduled during break slot {sid}",
                    time_slot_id=sid,
                    course_offering_id=offering.id,
                ))
            if prev_slot is not None:
                if slot.day_of_week != prev_slot.day_of_week or slot.slot_index != prev_slot.slot_index + 1:
                    conflicts.append(ConflictDetail(
                        conflict_type="NON_CONSECUTIVE_SLOTS",
                        message=f"Offering {offering.course_code} occupies non-consecutive slots {prev_slot.id} and {slot.id}",
                        time_slot_id=sid,
                        course_offering_id=offering.id,
                    ))
            prev_slot = slot

            # 5. Faculty availability
            if fac and sid in fac.unavailable_slot_ids:
                conflicts.append(ConflictDetail(
                    conflict_type="FACULTY_UNAVAILABLE",
                    message=f"Faculty {fac.name} is unavailable at slot {sid}",
                    time_slot_id=sid,
                    course_offering_id=offering.id,
                ))

            # 1. Faculty overlap & weekly hour count (including other published timetables)
            faculty_weekly_hours[entry.faculty_id] += 1
            fkey = (entry.faculty_id, sid)
            if fkey in ext_fac_slots:
                conflicts.append(ConflictDetail(
                    conflict_type="EXTERNAL_FACULTY_OVERLAP",
                    message=(
                        f"Faculty {fac.name if fac else entry.faculty_id} is already booked at slot {sid} "
                        f"in published timetable '{ext_fac_slots[fkey]}'"
                    ),
                    time_slot_id=sid,
                    course_offering_id=offering.id,
                ))
            if fkey in faculty_slot_map:
                conflicts.append(ConflictDetail(
                    conflict_type="FACULTY_OVERLAP",
                    message=f"Faculty {entry.faculty_id} double-booked at slot {sid}",
                    time_slot_id=sid,
                    course_offering_id=offering.id,
                ))
            else:
                faculty_slot_map[fkey] = offering.id

            # 2. Room overlap (including other published timetables)
            rkey = (entry.room_id, sid)
            if rkey in ext_room_slots:
                conflicts.append(ConflictDetail(
                    conflict_type="EXTERNAL_ROOM_OVERLAP",
                    message=(
                        f"Room {room.room_number if room else entry.room_id} is already booked at slot {sid} "
                        f"in published timetable '{ext_room_slots[rkey]}'"
                    ),
                    time_slot_id=sid,
                    course_offering_id=offering.id,
                ))
            if rkey in room_slot_map:
                conflicts.append(ConflictDetail(
                    conflict_type="ROOM_OVERLAP",
                    message=f"Room {entry.room_id} double-booked at slot {sid}",
                    time_slot_id=sid,
                    course_offering_id=offering.id,
                ))
            else:
                room_slot_map[rkey] = offering.id

            # Collect section slot occupancy for check #3 & #11
            section_slot_entries[(offering.section_id, sid)].append((offering.id, gid))

    # 3 & 11. Section overlap (allowing parallel electives of the SAME elective group)
    for (sec_id, sid), occ_list in section_slot_entries.items():
        if len(occ_list) <= 1:
            continue
        group_ids = {g for _, g in occ_list}
        # Only valid if ALL entries at this slot belong to the exact same parallel elective group
        if len(group_ids) == 1:
            only_gid = next(iter(group_ids))
            if only_gid is not None and only_gid in groups_by_id and groups_by_id[only_gid].must_be_parallel:
                continue
        conflicts.append(ConflictDetail(
            conflict_type="SECTION_OVERLAP",
            message=f"Section {sec_id} has conflicting classes {[o for o, _ in occ_list]} at slot {sid}",
            time_slot_id=sid,
        ))

    # 11b. Verify parallel elective groups actually share identical time slots
    for g in request.elective_groups:
        if g.must_be_parallel and len(g.offering_ids) > 1:
            first_slots = offering_occupied_slots.get(g.offering_ids[0], set())
            for other_oid in g.offering_ids[1:]:
                if offering_occupied_slots.get(other_oid, set()) != first_slots:
                    conflicts.append(ConflictDetail(
                        conflict_type="ELECTIVE_SYNC_VIOLATION",
                        message=f"Parallel elective group {g.code} offerings {g.offering_ids[0]} and {other_oid} are not synchronized",
                        course_offering_id=other_oid,
                    ))

    # 7. Required weekly sessions
    for o in request.course_offerings:
        actual = offering_session_counts.get(o.id, 0)
        if actual != o.sessions_per_week:
            conflicts.append(ConflictDetail(
                conflict_type="SESSION_COUNT_MISMATCH",
                message=f"Offering {o.course_code} requires {o.sessions_per_week} sessions/week, scheduled {actual}",
                course_offering_id=o.id,
            ))

    # 12. Faculty max_weekly_hours hard limit (including external published semester hours)
    for fid, hrs in faculty_weekly_hours.items():
        fac = faculty_by_id.get(fid)
        total_hrs = hrs + ext_fac_hours.get(fid, 0)
        if fac and total_hrs > fac.max_weekly_hours:
            ext_note = f" (+{ext_fac_hours[fid]}h in other published timetables)" if ext_fac_hours.get(fid, 0) > 0 else ""
            conflicts.append(ConflictDetail(
                conflict_type="FACULTY_MAX_WEEKLY_HOURS",
                message=f"Faculty {fac.name} scheduled for {hrs}h{ext_note} = {total_hrs}h/week, exceeding max_weekly_hours ({fac.max_weekly_hours})",
            ))

    return conflicts

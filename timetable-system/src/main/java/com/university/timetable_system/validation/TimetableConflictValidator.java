package com.university.timetable_system.validation;

import com.university.timetable_system.dto.SchedulerDtos.ConflictDetail;
import com.university.timetable_system.entity.*;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Independent Java-side conflict validator.
 * Verifies every occupied slot across faculty, room, section (including parallel elective groups),
 * room capacity, breaks, and room type.
 */
@Component
public class TimetableConflictValidator {

    public List<ConflictDetail> validate(List<TimetableEntry> entries, List<EntrySlot> entrySlots) {
        List<ConflictDetail> conflicts = new ArrayList<>();
        Set<String> facultySlotKeys = new HashSet<>();
        Set<String> roomSlotKeys = new HashSet<>();
        Map<String, List<EntrySlot>> sectionSlotMap = new HashMap<>();

        for (EntrySlot es : entrySlots) {
            Long sid = es.getTimeSlot().getId();

            if (Boolean.TRUE.equals(es.getTimeSlot().getIsBreak())) {
                conflicts.add(new ConflictDetail("BREAK_VIOLATION",
                        "Class scheduled during break slot " + es.getTimeSlot().getLabel(), sid, null));
            }

            String fKey = es.getFaculty().getId() + ":" + sid;
            if (!facultySlotKeys.add(fKey)) {
                conflicts.add(new ConflictDetail("FACULTY_OVERLAP",
                        "Faculty " + es.getFaculty().getUser().getFullName() + " double-booked at slot " + sid, sid, null));
            }

            String rKey = es.getRoom().getId() + ":" + sid;
            if (!roomSlotKeys.add(rKey)) {
                conflicts.add(new ConflictDetail("ROOM_OVERLAP",
                        "Room " + es.getRoom().getRoomNumber() + " double-booked at slot " + sid, sid, null));
            }

            String sKey = es.getSection().getId() + ":" + sid;
            sectionSlotMap.computeIfAbsent(sKey, k -> new ArrayList<>()).add(es);
        }

        for (List<EntrySlot> occList : sectionSlotMap.values()) {
            if (occList.size() <= 1) continue;
            // Allowed only if all entries belong to the same parallel elective group
            Set<Long> gids = new HashSet<>();
            boolean allParallel = true;
            for (EntrySlot es : occList) {
                if (es.getElectiveGroup() == null || !Boolean.TRUE.equals(es.getElectiveGroup().getMustBeParallel())) {
                    allParallel = false;
                    break;
                }
                gids.add(es.getElectiveGroup().getId());
            }
            if (!(allParallel && gids.size() == 1)) {
                EntrySlot first = occList.get(0);
                conflicts.add(new ConflictDetail("SECTION_OVERLAP",
                        "Section " + first.getSection().getName() + " double-booked at slot " + first.getTimeSlot().getId(),
                        first.getTimeSlot().getId(), null));
            }
        }

        for (TimetableEntry entry : entries) {
            CourseOffering co = entry.getCourseOffering();
            Room room = entry.getRoom();
            Section sec = co.getSection();

            if (!room.getRoomType().equals(co.getRequiredRoomType())) {
                conflicts.add(new ConflictDetail("ROOM_TYPE_MISMATCH",
                        "Offering " + co.getCourse().getCode() + " requires " + co.getRequiredRoomType() + " but assigned " + room.getRoomType(),
                        entry.getStartTimeSlot().getId(), co.getId()));
            }
            // Parallel elective capacity splits across options; core classes need full strength
            boolean isParallelElective = entrySlots.stream()
                    .anyMatch(es -> es.getTimetableEntry().getId().equals(entry.getId()) && es.getElectiveGroup() != null);
            int neededCap = isParallelElective ? (sec.getStudentStrength() + 1) / 2 : sec.getStudentStrength();
            if (room.getCapacity() < neededCap) {
                conflicts.add(new ConflictDetail("ROOM_CAPACITY",
                        "Room " + room.getRoomNumber() + " capacity (" + room.getCapacity() + ") < required (" + neededCap + ") for " + sec.getName(),
                        entry.getStartTimeSlot().getId(), co.getId()));
            }
        }

        return conflicts;
    }
}

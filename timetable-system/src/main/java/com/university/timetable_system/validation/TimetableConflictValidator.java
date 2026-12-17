package com.university.timetable_system.validation;

import com.university.timetable_system.dto.SchedulerDtos.ConflictDetail;
import com.university.timetable_system.entity.*;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Independent Java-side conflict validator.
 * Verifies every hard invariant across occupied slots:
 * 1. Faculty overlap (intra-timetable + other published timetables in the same semester)
 * 2. Room overlap (intra-timetable + other published timetables in the same semester)
 * 3. Section overlap (allowing parallel electives of the same ElectiveGroup)
 * 4. Room capacity (splitting across parallel elective offerings) and availability
 * 5. Faculty availability (unavailable slots) and course qualification
 * 6. Room type and required room features
 * 7. Required weekly session counts (when expectedOfferings context is supplied)
 * 8. Multi-slot duration consistency and consecutive slot contiguity
 * 9. Break slot exclusion
 * 10. Parallel elective group synchronization across offerings
 * 11. Faculty weekly workload limit (max_weekly_hours across current + published semester load)
 */
@Component
public class TimetableConflictValidator {

    public record ValidationContext(
            List<EntrySlot> externalPublishedSlots,
            Map<Long, Set<Long>> unavailableSlotsByFaculty,
            List<CourseOffering> expectedOfferings,
            List<ElectiveGroup> electiveGroups,
            boolean checkSessionCounts,
            boolean checkFacultyQualification
    ) {
        public static ValidationContext basic(List<EntrySlot> externalPublishedSlots) {
            return new ValidationContext(
                    externalPublishedSlots == null ? List.of() : externalPublishedSlots,
                    Map.of(),
                    List.of(),
                    List.of(),
                    false,
                    false
            );
        }
    }

    public List<ConflictDetail> validate(List<TimetableEntry> entries, List<EntrySlot> entrySlots) {
        return validate(entries, entrySlots, ValidationContext.basic(List.of()));
    }

    public List<ConflictDetail> validate(
            List<TimetableEntry> entries,
            List<EntrySlot> entrySlots,
            List<EntrySlot> externalPublishedSlots) {
        return validate(entries, entrySlots, ValidationContext.basic(externalPublishedSlots));
    }

    public List<ConflictDetail> validate(
            List<TimetableEntry> entries,
            List<EntrySlot> entrySlots,
            ValidationContext ctx) {
        List<ConflictDetail> conflicts = new ArrayList<>();
        List<TimetableEntry> safeEntries = entries == null ? List.of() : entries;
        List<EntrySlot> safeSlots = entrySlots == null ? List.of() : entrySlots;
        ValidationContext safeCtx = ctx == null ? ValidationContext.basic(List.of()) : ctx;

        Set<String> facultySlotKeys = new HashSet<>();
        Set<String> roomSlotKeys = new HashSet<>();
        Map<String, List<EntrySlot>> sectionSlotMap = new HashMap<>();
        Map<Long, Integer> facultyWeeklyHours = new HashMap<>();
        Map<Long, Faculty> facultyById = new HashMap<>();

        Map<String, String> extFacultySlotKeys = new HashMap<>();
        Map<String, String> extRoomSlotKeys = new HashMap<>();
        Map<Long, Integer> extFacultyHours = new HashMap<>();

        if (safeCtx.externalPublishedSlots() != null) {
            for (EntrySlot ext : safeCtx.externalPublishedSlots()) {
                Long sid = ext.getTimeSlot().getId();
                String ttName = ext.getTimetable() != null && ext.getTimetable().getName() != null
                        ? ext.getTimetable().getName()
                        : "another published timetable";
                extFacultySlotKeys.put(ext.getFaculty().getId() + ":" + sid, ttName);
                extRoomSlotKeys.put(ext.getRoom().getId() + ":" + sid, ttName);
                extFacultyHours.merge(ext.getFaculty().getId(), 1, Integer::sum);
            }
        }

        Map<Long, Set<Long>> unavailMap = safeCtx.unavailableSlotsByFaculty() != null
                ? safeCtx.unavailableSlotsByFaculty() : Map.of();

        // Collect occupied slots per TimetableEntry (supporting both persisted IDs and transient instances)
        Map<TimetableEntry, List<EntrySlot>> slotsByEntryIdentity = new IdentityHashMap<>();
        Map<Long, List<EntrySlot>> slotsByEntryId = new HashMap<>();
        Map<Long, Set<Long>> offeringOccupiedSlots = new HashMap<>();
        Map<Long, ElectiveGroup> uniqueElectiveGroups = new LinkedHashMap<>();
        Map<Long, ElectiveGroup> offeringToParallelGroup = new HashMap<>();
        boolean anyLinkedEntrySlots = false;

        if (safeCtx.electiveGroups() != null) {
            for (ElectiveGroup g : safeCtx.electiveGroups()) {
                if (g == null || g.getId() == null) continue;
                uniqueElectiveGroups.put(g.getId(), g);
                if (Boolean.TRUE.equals(g.getMustBeParallel()) && g.getOfferings() != null) {
                    for (CourseOffering co : g.getOfferings()) {
                        offeringToParallelGroup.put(co.getId(), g);
                    }
                }
            }
        }

        Set<String> reportedQualificationPairs = new HashSet<>();

        for (EntrySlot es : safeSlots) {
            Long sid = es.getTimeSlot().getId();
            Faculty fac = es.getFaculty();
            facultyById.put(fac.getId(), fac);
            facultyWeeklyHours.merge(fac.getId(), 1, Integer::sum);

            if (es.getElectiveGroup() != null && es.getElectiveGroup().getId() != null) {
                ElectiveGroup eg = es.getElectiveGroup();
                uniqueElectiveGroups.putIfAbsent(eg.getId(), eg);
                if (Boolean.TRUE.equals(eg.getMustBeParallel()) && eg.getOfferings() != null) {
                    for (CourseOffering co : eg.getOfferings()) {
                        offeringToParallelGroup.putIfAbsent(co.getId(), eg);
                    }
                }
            }

            CourseOffering linkedOffering = null;
            if (es.getTimetableEntry() != null) {
                anyLinkedEntrySlots = true;
                slotsByEntryIdentity.computeIfAbsent(es.getTimetableEntry(), k -> new ArrayList<>()).add(es);
                if (es.getTimetableEntry().getId() != null) {
                    slotsByEntryId.computeIfAbsent(es.getTimetableEntry().getId(), k -> new ArrayList<>()).add(es);
                }
                linkedOffering = es.getTimetableEntry().getCourseOffering();
                if (linkedOffering != null) {
                    offeringOccupiedSlots.computeIfAbsent(linkedOffering.getId(), k -> new HashSet<>()).add(sid);
                    if (es.getElectiveGroup() != null && Boolean.TRUE.equals(es.getElectiveGroup().getMustBeParallel())) {
                        offeringToParallelGroup.putIfAbsent(linkedOffering.getId(), es.getElectiveGroup());
                    }
                }
            }

            if (Boolean.TRUE.equals(es.getTimeSlot().getIsBreak())) {
                conflicts.add(new ConflictDetail("BREAK_VIOLATION",
                        "Class scheduled during break slot " + es.getTimeSlot().getLabel(), sid,
                        linkedOffering != null ? linkedOffering.getId() : null));
            }

            // Faculty unavailability check on every occupied slot
            Set<Long> facUnavail = unavailMap.get(fac.getId());
            if (facUnavail != null && facUnavail.contains(sid)) {
                String facName = fac.getUser() != null ? fac.getUser().getFullName() : ("Faculty #" + fac.getId());
                conflicts.add(new ConflictDetail("FACULTY_UNAVAILABLE",
                        "Faculty " + facName + " is unavailable at slot " + sid, sid,
                        linkedOffering != null ? linkedOffering.getId() : null));
            }

            // Faculty qualification check: always required for substitute faculty, and for primary faculty
            // when qualification checking is enabled and the faculty has an explicit qualification set.
            if (linkedOffering != null && linkedOffering.getCourse() != null) {
                Long courseId = linkedOffering.getCourse().getId();
                boolean isSubstitute = linkedOffering.getFaculty() == null
                        || !fac.getId().equals(linkedOffering.getFaculty().getId());
                Set<Course> qCourses = fac.getQualifiedCourses();
                boolean shouldCheckQual = isSubstitute
                        || (safeCtx.checkFacultyQualification() && qCourses != null && !qCourses.isEmpty());
                if (shouldCheckQual) {
                    boolean qualified = qCourses != null
                            && qCourses.stream().anyMatch(c -> Objects.equals(c.getId(), courseId));
                    if (!qualified && reportedQualificationPairs.add(fac.getId() + ":" + linkedOffering.getId())) {
                        String facName = fac.getUser() != null ? fac.getUser().getFullName() : ("Faculty #" + fac.getId());
                        conflicts.add(new ConflictDetail("FACULTY_UNQUALIFIED",
                                "Faculty " + facName + " is not qualified to teach "
                                        + linkedOffering.getCourse().getCode(),
                                sid, linkedOffering.getId()));
                    }
                }
            }

            String fKey = fac.getId() + ":" + sid;
            if (extFacultySlotKeys.containsKey(fKey)) {
                conflicts.add(new ConflictDetail("EXTERNAL_FACULTY_OVERLAP",
                        "Faculty " + fac.getUser().getFullName() + " is already booked at slot " + sid
                                + " in published timetable '" + extFacultySlotKeys.get(fKey) + "'",
                        sid, linkedOffering != null ? linkedOffering.getId() : null));
            }
            if (!facultySlotKeys.add(fKey)) {
                conflicts.add(new ConflictDetail("FACULTY_OVERLAP",
                        "Faculty " + fac.getUser().getFullName() + " double-booked at slot " + sid, sid,
                        linkedOffering != null ? linkedOffering.getId() : null));
            }

            String rKey = es.getRoom().getId() + ":" + sid;
            if (extRoomSlotKeys.containsKey(rKey)) {
                conflicts.add(new ConflictDetail("EXTERNAL_ROOM_OVERLAP",
                        "Room " + es.getRoom().getRoomNumber() + " is already booked at slot " + sid
                                + " in published timetable '" + extRoomSlotKeys.get(rKey) + "'",
                        sid, linkedOffering != null ? linkedOffering.getId() : null));
            }
            if (!roomSlotKeys.add(rKey)) {
                conflicts.add(new ConflictDetail("ROOM_OVERLAP",
                        "Room " + es.getRoom().getRoomNumber() + " double-booked at slot " + sid, sid,
                        linkedOffering != null ? linkedOffering.getId() : null));
            }

            String sKey = es.getSection().getId() + ":" + sid;
            sectionSlotMap.computeIfAbsent(sKey, k -> new ArrayList<>()).add(es);
        }

        for (Map.Entry<Long, Integer> e : facultyWeeklyHours.entrySet()) {
            Faculty fac = facultyById.get(e.getKey());
            if (fac != null && fac.getMaxWeeklyHours() != null) {
                int extHrs = extFacultyHours.getOrDefault(fac.getId(), 0);
                int total = e.getValue() + extHrs;
                if (total > fac.getMaxWeeklyHours()) {
                    String extNote = extHrs > 0 ? " (+" + extHrs + "h in other published timetables)" : "";
                    conflicts.add(new ConflictDetail("FACULTY_MAX_WEEKLY_HOURS",
                            "Faculty " + fac.getUser().getFullName() + " assigned " + e.getValue() + "h" + extNote
                                    + " = " + total + "h/week, exceeding max_weekly_hours (" + fac.getMaxWeeklyHours() + ")",
                            null, null));
                }
            }
        }

        for (List<EntrySlot> occList : sectionSlotMap.values()) {
            if (occList.size() <= 1) continue;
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

        Map<Long, Integer> offeringEntryCounts = new HashMap<>();
        Set<Long> scheduledOfferingIds = new HashSet<>();

        for (TimetableEntry entry : safeEntries) {
            CourseOffering co = entry.getCourseOffering();
            Room room = entry.getRoom();
            Section sec = co.getSection();
            offeringEntryCounts.merge(co.getId(), 1, Integer::sum);
            scheduledOfferingIds.add(co.getId());

            if (Boolean.FALSE.equals(room.getIsAvailable())) {
                conflicts.add(new ConflictDetail("ROOM_UNAVAILABLE",
                        "Room " + room.getRoomNumber() + " is marked unavailable for " + co.getCourse().getCode(),
                        entry.getStartTimeSlot().getId(), co.getId()));
            }
            if (!room.getRoomType().equals(co.getRequiredRoomType())) {
                conflicts.add(new ConflictDetail("ROOM_TYPE_MISMATCH",
                        "Offering " + co.getCourse().getCode() + " requires " + co.getRequiredRoomType() + " but assigned " + room.getRoomType(),
                        entry.getStartTimeSlot().getId(), co.getId()));
            }
            if (co.getRequiredFeatures() != null && !co.getRequiredFeatures().isEmpty()) {
                Set<Long> roomFeatIds = new HashSet<>();
                if (room.getFeatures() != null) {
                    room.getFeatures().forEach(rf -> roomFeatIds.add(rf.getId()));
                }
                for (RoomFeature reqFeat : co.getRequiredFeatures()) {
                    if (!roomFeatIds.contains(reqFeat.getId())) {
                        conflicts.add(new ConflictDetail("MISSING_ROOM_FEATURES",
                                "Room " + room.getRoomNumber() + " is missing required feature " + reqFeat.getName()
                                        + " for " + co.getCourse().getCode(),
                                entry.getStartTimeSlot().getId(), co.getId()));
                    }
                }
            }

            List<EntrySlot> entryOccSlots = slotsByEntryIdentity.get(entry);
            if ((entryOccSlots == null || entryOccSlots.isEmpty()) && entry.getId() != null) {
                entryOccSlots = slotsByEntryId.get(entry.getId());
            }

            // Parallel elective capacity splits across options; core classes need full strength
            ElectiveGroup parallelGroup = null;
            if (entryOccSlots != null) {
                parallelGroup = entryOccSlots.stream()
                        .map(EntrySlot::getElectiveGroup)
                        .filter(g -> g != null && Boolean.TRUE.equals(g.getMustBeParallel()))
                        .findFirst()
                        .orElse(null);
            }
            if (parallelGroup == null) {
                parallelGroup = offeringToParallelGroup.get(co.getId());
            }

            int neededCap = sec.getStudentStrength();
            if (parallelGroup != null) {
                int nOpts = (parallelGroup.getOfferings() != null && !parallelGroup.getOfferings().isEmpty())
                        ? parallelGroup.getOfferings().size() : 2;
                neededCap = Math.max(1, (neededCap + nOpts - 1) / nOpts);
            }
            if (room.getCapacity() < neededCap) {
                conflicts.add(new ConflictDetail("ROOM_CAPACITY",
                        "Room " + room.getRoomNumber() + " capacity (" + room.getCapacity() + ") < required (" + neededCap + ") for " + sec.getName(),
                        entry.getStartTimeSlot().getId(), co.getId()));
            }

            // Duration consistency & consecutive slots check across linked EntrySlots
            int expectedDuration = co.getDurationSlots() != null ? co.getDurationSlots() : 1;
            if (entry.getDurationSlots() != null && entry.getDurationSlots() != expectedDuration) {
                conflicts.add(new ConflictDetail("DURATION_MISMATCH",
                        "Offering " + co.getCourse().getCode() + " expects duration " + expectedDuration
                                + " slots, entry has " + entry.getDurationSlots(),
                        entry.getStartTimeSlot().getId(), co.getId()));
            }
            if (anyLinkedEntrySlots) {
                List<EntrySlot> sortedOcc = entryOccSlots != null ? new ArrayList<>(entryOccSlots) : new ArrayList<>();
                if (sortedOcc.size() != expectedDuration) {
                    conflicts.add(new ConflictDetail("DURATION_MISMATCH",
                            "Offering " + co.getCourse().getCode() + " expects " + expectedDuration
                                    + " occupied slots, got " + sortedOcc.size(),
                            entry.getStartTimeSlot().getId(), co.getId()));
                } else if (!sortedOcc.isEmpty()) {
                    sortedOcc.sort(Comparator.comparing(
                            es -> es.getSlotOrder() != null ? es.getSlotOrder() : Integer.MAX_VALUE));
                    if (entry.getStartTimeSlot() != null
                            && !Objects.equals(sortedOcc.get(0).getTimeSlot().getId(), entry.getStartTimeSlot().getId())) {
                        conflicts.add(new ConflictDetail("NON_CONSECUTIVE_SLOTS",
                                "Offering " + co.getCourse().getCode() + " first occupied slot "
                                        + sortedOcc.get(0).getTimeSlot().getId()
                                        + " does not match startTimeSlot " + entry.getStartTimeSlot().getId(),
                                entry.getStartTimeSlot().getId(), co.getId()));
                    }
                    for (int i = 1; i < sortedOcc.size(); i++) {
                        TimeSlot prev = sortedOcc.get(i - 1).getTimeSlot();
                        TimeSlot curr = sortedOcc.get(i).getTimeSlot();
                        if (!Objects.equals(prev.getDayOfWeek(), curr.getDayOfWeek())
                                || curr.getSlotIndex() != prev.getSlotIndex() + 1) {
                            conflicts.add(new ConflictDetail("NON_CONSECUTIVE_SLOTS",
                                    "Offering " + co.getCourse().getCode() + " occupies non-consecutive slots "
                                            + prev.getId() + " and " + curr.getId(),
                                    curr.getId(), co.getId()));
                        }
                    }
                }
            }
        }

        // Parallel elective group synchronization check across all offerings in the group
        for (ElectiveGroup g : uniqueElectiveGroups.values()) {
            if (!Boolean.TRUE.equals(g.getMustBeParallel())
                    || g.getOfferings() == null
                    || g.getOfferings().size() <= 1) {
                continue;
            }
            List<CourseOffering> groupOfferings = new ArrayList<>(g.getOfferings());
            groupOfferings.sort(Comparator.comparing(CourseOffering::getId));

            boolean anyScheduledInGroup = groupOfferings.stream()
                    .anyMatch(o -> scheduledOfferingIds.contains(o.getId()) || offeringOccupiedSlots.containsKey(o.getId()));
            if (!anyScheduledInGroup && !safeCtx.checkSessionCounts()) {
                continue;
            }

            CourseOffering first = groupOfferings.get(0);
            Set<Long> firstSlots = offeringOccupiedSlots.getOrDefault(first.getId(), Set.of());
            for (int i = 1; i < groupOfferings.size(); i++) {
                CourseOffering other = groupOfferings.get(i);
                Set<Long> otherSlots = offeringOccupiedSlots.getOrDefault(other.getId(), Set.of());
                if (!Objects.equals(firstSlots, otherSlots)) {
                    conflicts.add(new ConflictDetail("ELECTIVE_SYNC_VIOLATION",
                            "Parallel elective group " + g.getCode() + " offerings "
                                    + first.getCourse().getCode() + " and " + other.getCourse().getCode()
                                    + " are not synchronized across identical time slots",
                            null, other.getId()));
                }
            }
        }

        // Required weekly sessions check
        if (safeCtx.checkSessionCounts() && safeCtx.expectedOfferings() != null) {
            for (CourseOffering expected : safeCtx.expectedOfferings()) {
                int actual = offeringEntryCounts.getOrDefault(expected.getId(), 0);
                int required = expected.getSessionsPerWeek() != null ? expected.getSessionsPerWeek() : 0;
                if (actual != required) {
                    conflicts.add(new ConflictDetail("SESSION_COUNT_MISMATCH",
                            "Offering " + expected.getCourse().getCode() + " requires "
                                    + required + " sessions/week, scheduled " + actual,
                            null, expected.getId()));
                }
            }
        }

        return conflicts;
    }
}

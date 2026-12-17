package com.university.timetable_system.service;

import com.university.timetable_system.dto.SchedulerDtos.*;
import com.university.timetable_system.dto.TimetableDtos.*;
import com.university.timetable_system.entity.*;
import com.university.timetable_system.exception.ResourceNotFoundException;
import com.university.timetable_system.exception.SchedulingException;
import com.university.timetable_system.observer.TimetableEvent;
import com.university.timetable_system.repository.*;
import com.university.timetable_system.security.DepartmentAccessGuard;
import com.university.timetable_system.validation.TimetableConflictValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestTemplate;

import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ReallocationService {

    private final TimetableRepository timetableRepository;
    private final TimetableEntryRepository entryRepository;
    private final EntrySlotRepository entrySlotRepository;
    private final FacultyRepository facultyRepository;
    private final FacultyAvailabilityRepository availabilityRepository;
    private final RoomRepository roomRepository;
    private final TimeSlotRepository timeSlotRepository;
    private final UserRepository userRepository;
    private final ReallocationRequestRepository reallocationRepository;
    private final TimetableService timetableService;
    private final TimetableConflictValidator conflictValidator;
    private final ApplicationEventPublisher eventPublisher;
    private final RestTemplate restTemplate;
    private final DepartmentAccessGuard departmentAccessGuard;

    @Value("${app.scheduler.base-url}")
    private String schedulerBaseUrl;

    /**
     * Recommends substitute faculty / alternate rooms without holding a DB transaction
     * open across the external Python engine HTTP call.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> recommend(Long timetableId, ReallocateTriggerRequest req, String actorEmail) {
        Timetable tt = timetableRepository.findById(timetableId)
                .orElseThrow(() -> new ResourceNotFoundException("Timetable not found: " + timetableId));
        departmentAccessGuard.assertCanAccessDepartment(actorEmail, tt.getDepartment().getId());

        // Short read-only transactions on TimetableService (includes all university faculty + external published bookings)
        ScheduleEngineRequest ctx = timetableService.buildEngineContext(tt, 10, true);
        List<ScheduledEntryResult> currentEntries = timetableService.loadCurrentEntriesForEngine(timetableId);

        ReallocationEngineRequest engineReq = ReallocationEngineRequest.builder()
                .disruptionType(req.getDisruptionType())
                .affectedFacultyId(req.getAffectedFacultyId())
                .affectedRoomId(req.getAffectedRoomId())
                .affectedDayOfWeek(req.getAffectedDayOfWeek())
                .affectedSlotIds(req.getAffectedSlotIds() != null ? req.getAffectedSlotIds() : List.of())
                .reason(req.getReason() != null ? req.getReason() : "")
                .scheduleContext(ctx)
                .currentEntries(currentEntries)
                .build();

        String url = schedulerBaseUrl + "/api/v1/reallocate";
        try {
            return restTemplate.postForObject(url, engineReq, Map.class);
        } catch (Exception ex) {
            throw new SchedulingException("Dynamic reallocation engine error: " + ex.getMessage(), Map.of("url", url));
        }
    }

    /**
     * Re-validates a batch of proposed replacements against current live database state
     * BEFORE mutating any timetable rows (used by HITL agent approval).
     * Returns an empty list if valid, or human-readable reasons why the preview is stale/invalid.
     */
    @Transactional(readOnly = true)
    public List<String> validateBatchForApproval(Long timetableId, List<Map<String, Object>> replacements) {
        List<String> reasons = new ArrayList<>();
        if (replacements == null || replacements.isEmpty()) {
            reasons.add("No proposed replacements were stored with this agent run.");
            return reasons;
        }

        Timetable tt = timetableRepository.findById(timetableId).orElse(null);
        if (tt == null) {
            reasons.add("Timetable #" + timetableId + " no longer exists.");
            return reasons;
        }

        List<TimetableEntry> allEntries = entryRepository.findByTimetable_Id(timetableId);
        List<EntrySlot> allSlots = entrySlotRepository.findByTimetable_Id(timetableId);
        List<EntrySlot> externalPublished = entrySlotRepository.findPublishedSlotsInSemesterExcluding(
                tt.getSemester().getId(), timetableId);

        Map<Long, TimetableEntry> entryMap = allEntries.stream()
                .collect(Collectors.toMap(TimetableEntry::getId, e -> e));
        Map<Long, List<EntrySlot>> slotsByEntry = allSlots.stream()
                .collect(Collectors.groupingBy(es -> es.getTimetableEntry().getId()));
        Map<Long, Faculty> facultyMap = facultyRepository.findAll().stream()
                .collect(Collectors.toMap(Faculty::getId, f -> f));
        Map<Long, Room> roomMap = roomRepository.findAll().stream()
                .collect(Collectors.toMap(Room::getId, r -> r));
        Map<Long, TimeSlot> slotMap = timeSlotRepository.findAll().stream()
                .collect(Collectors.toMap(TimeSlot::getId, s -> s));

        Map<Long, Set<Long>> unavailCache = new HashMap<>();

        // Build simulated timetable state for batch conflict verification
        Map<Long, TimetableEntry> simEntryOverrides = new HashMap<>();
        Map<Long, List<EntrySlot>> simSlotOverrides = new HashMap<>();
        Set<Long> seenEntryIds = new HashSet<>();

        for (Map<String, Object> rep : replacements) {
            Long entryId = toLong(rep.get("entryId"));
            if (entryId == null) {
                reasons.add("Proposed replacement is missing an entryId.");
                continue;
            }
            if (!seenEntryIds.add(entryId)) {
                reasons.add("Duplicate replacement proposed for entry #" + entryId + ".");
                continue;
            }

            TimetableEntry origEntry = entryMap.get(entryId);
            if (origEntry == null) {
                reasons.add("Timetable entry #" + entryId + " no longer exists in timetable #" + timetableId + " (timetable may have been regenerated).");
                continue;
            }

            List<EntrySlot> origSlots = slotsByEntry.getOrDefault(entryId, List.of());
            Faculty currentFac = origSlots.isEmpty() ? origEntry.getCourseOffering().getFaculty() : origSlots.get(0).getFaculty();
            Room currentRoom = origEntry.getRoom();
            TimeSlot currentStart = origEntry.getStartTimeSlot();
            ElectiveGroup eg = origSlots.isEmpty() ? null : origSlots.get(0).getElectiveGroup();
            List<Long> currentOccIds = origSlots.stream().map(es -> es.getTimeSlot().getId()).sorted().toList();

            // 1. Staleness check against previewed original snapshot
            Long expFacId = toLong(rep.get("expectedFacultyId"));
            Long expRoomId = toLong(rep.get("expectedRoomId"));
            Long expStartId = toLong(rep.get("expectedStartSlotId"));
            List<Long> expOccIds = toLongList(rep.get("expectedOccupiedSlotIds"));

            if (expFacId != null && !expFacId.equals(currentFac.getId())) {
                reasons.add("Entry #" + entryId + " (" + origEntry.getCourseOffering().getCourse().getCode()
                        + ") faculty changed since preview (expected #" + expFacId + ", now #" + currentFac.getId() + ").");
            }
            if (expRoomId != null && !expRoomId.equals(currentRoom.getId())) {
                reasons.add("Entry #" + entryId + " (" + origEntry.getCourseOffering().getCourse().getCode()
                        + ") room changed since preview (expected #" + expRoomId + ", now #" + currentRoom.getId() + ").");
            }
            if (expStartId != null && !expStartId.equals(currentStart.getId())) {
                reasons.add("Entry #" + entryId + " (" + origEntry.getCourseOffering().getCourse().getCode()
                        + ") start time slot changed since preview.");
            }
            if (!expOccIds.isEmpty()) {
                List<Long> sortedExp = expOccIds.stream().sorted().toList();
                if (!sortedExp.equals(currentOccIds)) {
                    reasons.add("Entry #" + entryId + " (" + origEntry.getCourseOffering().getCourse().getCode()
                            + ") occupied slots changed since preview.");
                }
            }

            // 2. Validate target faculty, qualification, room, slots, and availability
            String strategy = String.valueOf(rep.getOrDefault("strategy", ""));
            Long subFacId = toLong(rep.get("substituteFacultyId"));
            Long altRoomId = toLong(rep.get("alternateRoomId"));
            Long newStartId = toLong(rep.get("newStartSlotId"));
            List<Long> newOccIds = toLongList(rep.get("newOccupiedSlotIds"));

            Faculty targetFac = subFacId != null ? facultyMap.get(subFacId) : currentFac;
            if (targetFac == null) {
                reasons.add("Substitute faculty #" + subFacId + " no longer exists.");
                continue;
            }
            if ("SUBSTITUTE_FACULTY".equals(strategy)) {
                Long courseId = origEntry.getCourseOffering().getCourse().getId();
                boolean qualified = targetFac.getQualifiedCourses().stream()
                        .anyMatch(c -> c.getId().equals(courseId));
                if (!qualified) {
                    reasons.add("Faculty " + targetFac.getUser().getFullName() + " is not qualified for "
                            + origEntry.getCourseOffering().getCourse().getCode() + ".");
                }
            }

            Room targetRoom = altRoomId != null ? roomMap.get(altRoomId) : currentRoom;
            if (targetRoom == null) {
                reasons.add("Target room #" + altRoomId + " no longer exists.");
                continue;
            }

            TimeSlot targetStart = newStartId != null ? slotMap.get(newStartId) : currentStart;
            if (targetStart == null) {
                reasons.add("Target start time slot #" + newStartId + " no longer exists.");
                continue;
            }

            List<Long> effectiveSlotIds = !newOccIds.isEmpty()
                    ? newOccIds
                    : origSlots.stream().map(es -> es.getTimeSlot().getId()).toList();
            if (effectiveSlotIds.size() != origEntry.getDurationSlots()) {
                reasons.add("Entry #" + entryId + " requires " + origEntry.getDurationSlots()
                        + " slot(s), got " + effectiveSlotIds.size() + ".");
                continue;
            }

            Set<Long> targetFacUnavail = unavailCache.computeIfAbsent(targetFac.getId(), fid ->
                    availabilityRepository.findByFaculty_Id(fid).stream()
                            .filter(a -> Boolean.FALSE.equals(a.getIsAvailable()))
                            .map(a -> a.getTimeSlot().getId())
                            .collect(Collectors.toSet()));

            List<TimeSlot> resolvedSlots = new ArrayList<>();
            TimeSlot prev = null;
            boolean slotBad = false;
            for (Long sid : effectiveSlotIds) {
                TimeSlot ts = slotMap.get(sid);
                if (ts == null) {
                    reasons.add("Target time slot #" + sid + " no longer exists.");
                    slotBad = true;
                    break;
                }
                if (prev != null && (!prev.getDayOfWeek().equals(ts.getDayOfWeek())
                        || ts.getSlotIndex() != prev.getSlotIndex() + 1)) {
                    reasons.add("Target slots for entry #" + entryId + " are not consecutive.");
                    slotBad = true;
                    break;
                }
                if (targetFacUnavail.contains(sid)) {
                    reasons.add("Faculty " + targetFac.getUser().getFullName()
                            + " is now unavailable at slot #" + sid + " (" + ts.getLabel() + ").");
                    slotBad = true;
                }
                resolvedSlots.add(ts);
                prev = ts;
            }
            if (slotBad) {
                continue;
            }

            TimetableEntry simEntry = TimetableEntry.builder()
                    .id(origEntry.getId())
                    .timetable(tt)
                    .courseOffering(origEntry.getCourseOffering())
                    .room(targetRoom)
                    .startTimeSlot(targetStart)
                    .durationSlots(origEntry.getDurationSlots())
                    .entryStatus(origEntry.getEntryStatus())
                    .build();
            simEntryOverrides.put(entryId, simEntry);

            List<EntrySlot> simSlots = new ArrayList<>();
            int order = 1;
            for (TimeSlot ts : resolvedSlots) {
                simSlots.add(EntrySlot.builder()
                        .timetableEntry(simEntry)
                        .timetable(tt)
                        .timeSlot(ts)
                        .room(targetRoom)
                        .faculty(targetFac)
                        .section(origEntry.getCourseOffering().getSection())
                        .electiveGroup(eg)
                        .slotOrder(order++)
                        .build());
            }
            simSlotOverrides.put(entryId, simSlots);
        }

        // 3. Simulate full resulting schedule and validate ALL hard constraints + other PUBLISHED timetables
        List<TimetableEntry> simAllEntries = allEntries.stream()
                .map(e -> simEntryOverrides.getOrDefault(e.getId(), e))
                .toList();
        List<EntrySlot> simAllSlots = new ArrayList<>();
        for (TimetableEntry e : allEntries) {
            simAllSlots.addAll(simSlotOverrides.getOrDefault(e.getId(), slotsByEntry.getOrDefault(e.getId(), List.of())));
        }

        TimetableConflictValidator.ValidationContext valCtx = timetableService.buildValidationContext(
                tt.getDepartment().getId(),
                tt.getSemester().getId(),
                externalPublished,
                null,
                null,
                false,
                true
        );
        List<ConflictDetail> conflicts = conflictValidator.validate(simAllEntries, simAllSlots, valCtx);
        for (ConflictDetail c : conflicts) {
            reasons.add("[" + c.getConflictType() + "] " + c.getMessage());
        }

        return reasons;
    }

    @Transactional
    public ReallocationRequestEntity apply(Long timetableId, ReallocateApplyRequest req, String actorEmail) {
        return applyBatch(timetableId, List.of(req), actorEmail).get(0);
    }

    /**
     * Applies one or more dynamic reallocation changes atomically inside a SINGLE
     * database transaction, verifying qualifications, live faculty availability,
     * zero internal conflicts, max_weekly_hours, and zero conflicts with other
     * PUBLISHED timetables in the same semester.
     */
    @Transactional
    public List<ReallocationRequestEntity> applyBatch(
            Long timetableId,
            List<ReallocateApplyRequest> requests,
            String actorEmail) {
        if (requests == null || requests.isEmpty()) {
            throw new IllegalArgumentException("At least one reallocation request is required.");
        }

        Timetable tt = timetableRepository.findById(timetableId)
                .orElseThrow(() -> new ResourceNotFoundException("Timetable not found: " + timetableId));
        User actor = userRepository.findByEmail(actorEmail).orElse(null);
        departmentAccessGuard.assertCanAccessDepartment(actor, tt.getDepartment().getId());

        List<EntrySlot> externalPublished = entrySlotRepository.findPublishedSlotsInSemesterExcluding(
                tt.getSemester().getId(), timetableId);

        record PreparedChange(
                ReallocateApplyRequest req,
                TimetableEntry entry,
                Faculty origFaculty,
                Room origRoom,
                TimeSlot origStart,
                ElectiveGroup electiveGroup,
                Faculty newFaculty,
                Room newRoom,
                TimeSlot newStart,
                List<TimeSlot> newSlots
        ) {}

        List<PreparedChange> prepared = new ArrayList<>();
        Map<Long, Set<Long>> unavailCache = new HashMap<>();

        // Phase 1: Load and validate every target before mutating any row
        for (ReallocateApplyRequest req : requests) {
            TimetableEntry entry = entryRepository.findById(req.getEntryId())
                    .orElseThrow(() -> new ResourceNotFoundException("Timetable entry not found: " + req.getEntryId()));
            if (!entry.getTimetable().getId().equals(timetableId)) {
                throw new IllegalArgumentException("Entry #" + req.getEntryId() + " does not belong to timetable #" + timetableId);
            }

            List<EntrySlot> existingSlots = entrySlotRepository.findByTimetableEntry_Id(entry.getId());
            Faculty origFaculty = existingSlots.isEmpty() ? entry.getCourseOffering().getFaculty() : existingSlots.get(0).getFaculty();
            Room origRoom = entry.getRoom();
            TimeSlot origStart = entry.getStartTimeSlot();
            ElectiveGroup eg = existingSlots.isEmpty() ? null : existingSlots.get(0).getElectiveGroup();

            Faculty newFaculty = req.getSubstituteFacultyId() != null
                    ? facultyRepository.findById(req.getSubstituteFacultyId())
                            .orElseThrow(() -> new ResourceNotFoundException("Substitute faculty not found: " + req.getSubstituteFacultyId()))
                    : origFaculty;

            if ("SUBSTITUTE_FACULTY".equals(req.getStrategy())) {
                Long courseId = entry.getCourseOffering().getCourse().getId();
                boolean qualified = newFaculty.getQualifiedCourses().stream()
                        .anyMatch(c -> c.getId().equals(courseId));
                if (!qualified) {
                    throw new SchedulingException(
                            "Reallocation aborted: " + newFaculty.getUser().getFullName()
                                    + " is not qualified to teach " + entry.getCourseOffering().getCourse().getCode(),
                            Map.of("entryId", entry.getId(), "substituteFacultyId", newFaculty.getId()));
                }
            }

            Room newRoom = req.getAlternateRoomId() != null
                    ? roomRepository.findById(req.getAlternateRoomId())
                            .orElseThrow(() -> new ResourceNotFoundException("Alternate room not found: " + req.getAlternateRoomId()))
                    : origRoom;

            TimeSlot newStart = req.getNewStartSlotId() != null
                    ? timeSlotRepository.findById(req.getNewStartSlotId())
                            .orElseThrow(() -> new ResourceNotFoundException("Start time slot not found: " + req.getNewStartSlotId()))
                    : origStart;

            List<Long> newSlotIds = (req.getNewOccupiedSlotIds() != null && !req.getNewOccupiedSlotIds().isEmpty())
                    ? req.getNewOccupiedSlotIds()
                    : existingSlots.stream().map(es -> es.getTimeSlot().getId()).toList();

            Set<Long> facUnavail = unavailCache.computeIfAbsent(newFaculty.getId(), fid ->
                    availabilityRepository.findByFaculty_Id(fid).stream()
                            .filter(a -> Boolean.FALSE.equals(a.getIsAvailable()))
                            .map(a -> a.getTimeSlot().getId())
                            .collect(Collectors.toSet()));

            List<TimeSlot> resolvedSlots = new ArrayList<>();
            for (Long sid : newSlotIds) {
                TimeSlot ts = timeSlotRepository.findById(sid)
                        .orElseThrow(() -> new ResourceNotFoundException("TimeSlot not found: " + sid));
                if (facUnavail.contains(sid)) {
                    throw new SchedulingException(
                            "Reallocation aborted: " + newFaculty.getUser().getFullName()
                                    + " is unavailable at slot " + ts.getLabel(),
                            Map.of("entryId", entry.getId(), "timeSlotId", sid));
                }
                resolvedSlots.add(ts);
            }

            prepared.add(new PreparedChange(
                    req, entry, origFaculty, origRoom, origStart, eg, newFaculty, newRoom, newStart, resolvedSlots));
        }

        // Phase 2: Clear old entry_slots for ALL entries in the batch first to avoid intermediate UNIQUE collisions on swaps
        for (PreparedChange p : prepared) {
            entrySlotRepository.deleteByTimetableEntry_Id(p.entry().getId());
        }
        entrySlotRepository.flush();

        // Phase 3: Update all entries and insert all replacement entry_slots
        for (PreparedChange p : prepared) {
            TimetableEntry entry = p.entry();
            entry.setRoom(p.newRoom());
            entry.setStartTimeSlot(p.newStart());
            entryRepository.save(entry);

            int order = 1;
            for (TimeSlot ts : p.newSlots()) {
                entrySlotRepository.save(EntrySlot.builder()
                        .timetableEntry(entry)
                        .timetable(tt)
                        .timeSlot(ts)
                        .room(p.newRoom())
                        .faculty(p.newFaculty())
                        .section(entry.getCourseOffering().getSection())
                        .electiveGroup(p.electiveGroup())
                        .slotOrder(order++)
                        .build());
            }
        }
        entrySlotRepository.flush();

        // Phase 4: Independently re-validate all hard invariants across current + other PUBLISHED timetables in same semester
        TimetableConflictValidator.ValidationContext valCtx = timetableService.buildValidationContext(
                tt.getDepartment().getId(),
                tt.getSemester().getId(),
                externalPublished,
                null,
                null,
                false,
                true
        );
        List<ConflictDetail> conflicts = conflictValidator.validate(
                entryRepository.findByTimetable_Id(timetableId),
                entrySlotRepository.findByTimetable_Id(timetableId),
                valCtx
        );
        if (!conflicts.isEmpty()) {
            throw new SchedulingException("Reallocation aborted: would introduce conflicts", Map.of("conflicts", conflicts));
        }

        // Phase 5: Persist audit records & publish notification event
        List<ReallocationRequestEntity> logs = new ArrayList<>();
        List<String> summaryBits = new ArrayList<>();
        for (PreparedChange p : prepared) {
            ReallocateApplyRequest req = p.req();
            ReallocationRequestEntity log = reallocationRepository.save(ReallocationRequestEntity.builder()
                    .timetable(tt)
                    .timetableEntry(p.entry())
                    .disruptionType(req.getDisruptionType())
                    .reason(req.getReason())
                    .originalFaculty(p.origFaculty())
                    .substituteFaculty(p.newFaculty())
                    .originalRoom(p.origRoom())
                    .alternateRoom(p.newRoom())
                    .originalStartSlot(p.origStart())
                    .newStartSlot(p.newStart())
                    .strategyApplied(req.getStrategy())
                    .responseTimeMs(req.getResponseTimeMs() != null ? req.getResponseTimeMs() : 0.0)
                    .status("APPLIED")
                    .requestedBy(actor)
                    .build());
            logs.add(log);
            summaryBits.add(p.entry().getCourseOffering().getCourse().getCode()
                    + " -> Faculty=" + p.newFaculty().getUser().getFullName()
                    + ", Room=" + p.newRoom().getRoomNumber());
        }

        eventPublisher.publishEvent(new TimetableEvent(this, tt, "PUBLISHED",
                "Dynamic Reallocation applied (" + logs.size() + " class(es), recurring weekly timetable updated): "
                        + String.join("; ", summaryBits)));

        return logs;
    }

    public List<ReallocationRequestEntity> history(Long timetableId) {
        return reallocationRepository.findByTimetable_IdOrderByCreatedAtDesc(timetableId);
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> runBenchmark() {
        String url = schedulerBaseUrl + "/api/v1/benchmark";
        try {
            return restTemplate.getForObject(url, Map.class);
        } catch (Exception ex) {
            throw new SchedulingException("Benchmark service unavailable at " + url + ": " + ex.getMessage(), Map.of("url", url));
        }
    }

    private Long toLong(Object val) {
        if (val == null || val.toString().isBlank()) return null;
        return Long.valueOf(val.toString());
    }

    private List<Long> toLongList(Object val) {
        if (val instanceof List<?> raw) {
            return raw.stream().filter(Objects::nonNull).map(o -> Long.valueOf(o.toString())).toList();
        }
        return List.of();
    }
}

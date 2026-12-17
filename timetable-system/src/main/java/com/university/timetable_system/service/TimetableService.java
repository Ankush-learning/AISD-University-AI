package com.university.timetable_system.service;

import com.university.timetable_system.dto.SchedulerDtos.*;
import com.university.timetable_system.dto.TimetableDtos.*;
import com.university.timetable_system.entity.*;
import com.university.timetable_system.exception.ResourceNotFoundException;
import com.university.timetable_system.exception.SchedulingException;
import com.university.timetable_system.exception.StaleApprovalException;
import com.university.timetable_system.observer.TimetableEvent;
import com.university.timetable_system.repository.*;
import com.university.timetable_system.security.DepartmentAccessGuard;
import com.university.timetable_system.service.factory.TimetableVersionFactory;
import com.university.timetable_system.service.strategy.SchedulingStrategy;
import com.university.timetable_system.validation.TimetableConflictValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class TimetableService {

    private final TimetableRepository timetableRepository;
    private final TimetableEntryRepository entryRepository;
    private final EntrySlotRepository entrySlotRepository;
    private final TimetableVersionRepository versionRepository;
    private final DepartmentRepository departmentRepository;
    private final SemesterRepository semesterRepository;
    private final SectionRepository sectionRepository;
    private final FacultyRepository facultyRepository;
    private final CourseOfferingRepository offeringRepository;
    private final ElectiveGroupRepository electiveGroupRepository;
    private final RoomRepository roomRepository;
    private final TimeSlotRepository timeSlotRepository;
    private final FacultyAvailabilityRepository availabilityRepository;
    private final FacultyPreferenceRepository preferenceRepository;
    private final SchedulingConstraintRepository constraintRepository;
    private final UserRepository userRepository;

    private final SchedulingStrategy schedulingStrategy;
    private final TimetableConflictValidator conflictValidator;
    private final TimetableVersionFactory versionFactory;
    private final ApplicationEventPublisher eventPublisher;
    private final DepartmentAccessGuard departmentAccessGuard;
    private final TransactionTemplate transactionTemplate;

    public List<Timetable> listAll() {
        return timetableRepository.findAllByOrderByCreatedAtDesc();
    }

    @Transactional(readOnly = true)
    public TimetableDetailResponse getDetail(Long id) {
        Timetable tt = timetableRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Timetable not found: " + id));
        return toDetailResponse(tt, List.of());
    }

    /**
     * Generates a timetable without holding a DB transaction open during the external
     * Python OR-Tools solver HTTP call.
     */
    public TimetableDetailResponse generate(GenerateRequest req, String actorEmail) {
        Department dept = departmentRepository.findById(req.getDepartmentId())
                .orElseThrow(() -> new ResourceNotFoundException("Department not found"));
        Semester sem = semesterRepository.findById(req.getSemesterId())
                .orElseThrow(() -> new ResourceNotFoundException("Semester not found"));
        User actor = userRepository.findByEmail(actorEmail).orElse(null);
        departmentAccessGuard.assertCanAccessDepartment(actor, dept.getId());

        String ttName = (req.getName() != null && !req.getName().isBlank())
                ? req.getName()
                : dept.getCode() + " - " + sem.getName() + " Timetable";

        Timetable contextStub = Timetable.builder().department(dept).semester(sem).build();
        ScheduleEngineRequest engineReq = buildEngineContext(contextStub, req.getTimeLimitSeconds(), true);
        if (engineReq.getCourseOfferings().isEmpty()) {
            throw new SchedulingException(
                    "No course offerings found for department " + dept.getCode() + " and semester " + sem.getName(),
                    Map.of("departmentId", dept.getId(), "semesterId", sem.getId()));
        }

        // External HTTP solve runs outside any DB transaction
        ScheduleEngineResponse engineRes = schedulingStrategy.solve(engineReq);
        assertFeasibleSolverResponse(engineRes);

        return inWriteTx(() -> {
            Timetable tt = timetableRepository.save(Timetable.builder()
                    .department(dept)
                    .semester(sem)
                    .name(ttName)
                    .status("DRAFT")
                    .createdBy(actor)
                    .build());
            return persistSolvedEntries(tt, engineRes, actor, "Initial automatic generation");
        });
    }

    /**
     * Regenerates an existing timetable without holding a DB transaction open during
     * the external Python OR-Tools solver HTTP call.
     */
    public TimetableDetailResponse regenerate(Long timetableId, Integer timeLimitSeconds, String actorEmail) {
        Timetable tt = timetableRepository.findById(timetableId)
                .orElseThrow(() -> new ResourceNotFoundException("Timetable not found: " + timetableId));
        User actor = userRepository.findByEmail(actorEmail).orElse(null);
        departmentAccessGuard.assertCanAccessDepartment(actor, tt.getDepartment().getId());

        int limit = timeLimitSeconds != null ? timeLimitSeconds : 30;
        ScheduleEngineRequest engineReq = buildEngineContext(tt, limit, true);
        if (engineReq.getCourseOfferings().isEmpty()) {
            throw new SchedulingException(
                    "No course offerings found for department " + tt.getDepartment().getCode()
                            + " and semester " + tt.getSemester().getName(),
                    Map.of("departmentId", tt.getDepartment().getId(), "semesterId", tt.getSemester().getId()));
        }

        // External HTTP solve runs outside any DB transaction
        ScheduleEngineResponse engineRes = schedulingStrategy.solve(engineReq);
        assertFeasibleSolverResponse(engineRes);

        return inWriteTx(() -> {
            Timetable managed = timetableRepository.findById(timetableId)
                    .orElseThrow(() -> new ResourceNotFoundException("Timetable not found: " + timetableId));
            entrySlotRepository.deleteByTimetable_Id(timetableId);
            entryRepository.deleteByTimetable_Id(timetableId);
            entrySlotRepository.flush();
            entryRepository.flush();

            managed.setStatus("DRAFT");
            managed.setReviewComments(null);
            return persistSolvedEntries(managed, engineRes, actor, "Regenerated timetable");
        });
    }

    /**
     * Builds the scheduling context using ONE consistent university-wide faculty set
     * across preview, generation, reallocation, and approval validation, plus all
     * bookings from other PUBLISHED timetables in the same semester.
     */
    @Transactional(readOnly = true)
    public ScheduleEngineRequest buildEngineContext(Timetable tt, Integer timeLimitSeconds, boolean includeAllFaculty) {
        Long deptId = tt.getDepartment().getId();
        Long semId = tt.getSemester().getId();

        List<TimeSlot> allSlots = timeSlotRepository.findAllByOrderByDayOfWeekAscSlotIndexAsc();
        List<Room> allRooms = roomRepository.findAll();
        List<Section> sections = sectionRepository.findByProgram_Department_IdAndSemester_Id(deptId, semId);
        // Always use the exact same faculty set (all university faculty) for preview, solve, and validation
        List<Faculty> facultyList = facultyRepository.findAll();
        List<CourseOffering> offerings = offeringRepository.findBySection_Program_Department_IdAndSection_Semester_Id(deptId, semId);
        List<ElectiveGroup> electiveGroups = electiveGroupRepository.findByDepartment_IdAndSemester_Id(deptId, semId);
        List<SchedulingConstraint> constraints = constraintRepository.findByDepartment_IdOrDepartmentIsNull(deptId);
        List<EntrySlot> externalPublished = entrySlotRepository.findPublishedSlotsInSemesterExcluding(semId, tt.getId());

        Map<Long, Long> offeringToGroupId = new HashMap<>();
        for (ElectiveGroup eg : electiveGroups) {
            for (CourseOffering co : eg.getOfferings()) {
                offeringToGroupId.put(co.getId(), eg.getId());
            }
        }

        List<ExternalBookingPayload> externalBookings = externalPublished.stream()
                .map(es -> ExternalBookingPayload.builder()
                        .timetableId(es.getTimetable().getId())
                        .timetableName(es.getTimetable().getName())
                        .facultyId(es.getFaculty().getId())
                        .roomId(es.getRoom().getId())
                        .timeSlotId(es.getTimeSlot().getId())
                        .build())
                .toList();

        return ScheduleEngineRequest.builder()
                .departmentId(deptId)
                .semesterId(semId)
                .timeLimitSeconds(timeLimitSeconds != null ? timeLimitSeconds : 30)
                .timeSlots(allSlots.stream().map(s -> TimeSlotPayload.builder()
                        .id(s.getId()).dayOfWeek(s.getDayOfWeek()).slotIndex(s.getSlotIndex())
                        .startTime(s.getStartTime().toString()).endTime(s.getEndTime().toString())
                        .durationMinutes(s.getDurationMinutes()).isBreak(s.getIsBreak()).build()).toList())
                .rooms(allRooms.stream().map(r -> RoomPayload.builder()
                        .id(r.getId()).roomNumber(r.getRoomNumber()).building(r.getBuilding())
                        .capacity(r.getCapacity()).roomType(r.getRoomType()).isAvailable(r.getIsAvailable())
                        .featureIds(r.getFeatures().stream().map(RoomFeature::getId).toList()).build()).toList())
                .sections(sections.stream().map(s -> SectionPayload.builder()
                        .id(s.getId()).name(s.getName()).studentStrength(s.getStudentStrength()).build()).toList())
                .faculty(facultyList.stream().map(f -> {
                    List<Long> unavail = availabilityRepository.findByFaculty_Id(f.getId()).stream()
                            .filter(a -> Boolean.FALSE.equals(a.getIsAvailable()))
                            .map(a -> a.getTimeSlot().getId()).toList();
                    List<FacultyPreference> prefs = preferenceRepository.findByFaculty_Id(f.getId());
                    List<Long> prefIds = prefs.stream().filter(p -> "PREFERRED".equals(p.getPreferenceLevel()))
                            .map(p -> p.getTimeSlot().getId()).toList();
                    List<Long> avoidIds = prefs.stream().filter(p -> "AVOID".equals(p.getPreferenceLevel()))
                            .map(p -> p.getTimeSlot().getId()).toList();
                    List<Long> qualifiedIds = f.getQualifiedCourses().stream().map(Course::getId).toList();
                    return FacultyPayload.builder()
                            .id(f.getId()).name(f.getUser().getFullName())
                            .departmentId(f.getDepartment().getId())
                            .maxWeeklyHours(f.getMaxWeeklyHours()).maxConsecutiveHours(f.getMaxConsecutiveHours())
                            .unavailableSlotIds(unavail).preferredSlotIds(prefIds).avoidSlotIds(avoidIds)
                            .qualifiedCourseIds(qualifiedIds).build();
                }).toList())
                .courseOfferings(offerings.stream().map(co -> CourseOfferingPayload.builder()
                        .id(co.getId()).courseId(co.getCourse().getId())
                        .courseCode(co.getCourse().getCode()).courseTitle(co.getCourse().getTitle())
                        .difficultyLevel(co.getCourse().getDifficultyLevel())
                        .sectionId(co.getSection().getId()).facultyId(co.getFaculty().getId())
                        .sessionsPerWeek(co.getSessionsPerWeek()).durationSlots(co.getDurationSlots())
                        .sessionType(co.getSessionType()).requiredRoomType(co.getRequiredRoomType())
                        .requiredFeatureIds(co.getRequiredFeatures().stream().map(RoomFeature::getId).toList())
                        .preferredSlotId(co.getPreferredSlot() != null ? co.getPreferredSlot().getId() : null)
                        .electiveGroupId(offeringToGroupId.get(co.getId()))
                        .build()).toList())
                .electiveGroups(electiveGroups.stream().map(eg -> ElectiveGroupPayload.builder()
                        .id(eg.getId()).code(eg.getCode()).name(eg.getName())
                        .sectionId(eg.getSection().getId())
                        .offeringIds(eg.getOfferings().stream().map(CourseOffering::getId).toList())
                        .mustBeParallel(eg.getMustBeParallel())
                        .build()).toList())
                .constraints(constraints.stream().map(c -> ConstraintPayload.builder()
                        .constraintCode(c.getConstraintCode()).constraintType(c.getConstraintType())
                        .weight(c.getWeight()).isEnabled(c.getIsEnabled()).build()).toList())
                .externalBookings(externalBookings)
                .build();
    }

    @Transactional(readOnly = true)
    public List<ScheduledEntryResult> loadCurrentEntriesForEngine(Long timetableId) {
        if (timetableId == null) {
            return List.of();
        }
        List<TimetableEntry> entries = entryRepository.findByTimetable_Id(timetableId);
        List<EntrySlot> allSlots = entrySlotRepository.findByTimetable_Id(timetableId);
        Map<Long, List<EntrySlot>> byEntry = allSlots.stream()
                .collect(Collectors.groupingBy(es -> es.getTimetableEntry().getId()));
        return entries.stream().map(e -> {
            List<EntrySlot> esList = byEntry.getOrDefault(e.getId(), List.of());
            Faculty activeFac = esList.isEmpty() ? e.getCourseOffering().getFaculty() : esList.get(0).getFaculty();
            Long egId = esList.isEmpty() || esList.get(0).getElectiveGroup() == null
                    ? null : esList.get(0).getElectiveGroup().getId();
            return ScheduledEntryResult.builder()
                    .entryId(e.getId())
                    .courseOfferingId(e.getCourseOffering().getId())
                    .roomId(e.getRoom().getId())
                    .startTimeSlotId(e.getStartTimeSlot().getId())
                    .occupiedTimeSlotIds(esList.stream().map(es -> es.getTimeSlot().getId()).toList())
                    .durationSlots(e.getDurationSlots())
                    .facultyId(activeFac.getId())
                    .sectionId(e.getCourseOffering().getSection().getId())
                    .electiveGroupId(egId)
                    .build();
        }).toList();
    }

    /**
     * Re-validates exact previewed entries against current live database state (including
     * current faculty availability, room availability/capacity/features, offering definitions,
     * max_weekly_hours, and bookings in other PUBLISHED timetables in the same semester)
     * and persists those EXACT entries WITHOUT calling the solver again.
     *
     * Throws StaleApprovalException (without persisting any timetable rows) if stale or invalid.
     */
    @Transactional(noRollbackFor = StaleApprovalException.class)
    public TimetableDetailResponse validateAndPersistPreviewedTimetable(
            Long deptId,
            Long semId,
            String name,
            Map<String, Object> metadata,
            List<ScheduledEntryResult> previewEntries,
            User actor) {
        Department dept = departmentRepository.findById(deptId)
                .orElseThrow(() -> new StaleApprovalException("Department #" + deptId + " no longer exists.", Map.of("departmentId", deptId)));
        Semester sem = semesterRepository.findById(semId)
                .orElseThrow(() -> new StaleApprovalException("Semester #" + semId + " no longer exists.", Map.of("semesterId", semId)));

        if (previewEntries == null || previewEntries.isEmpty()) {
            throw new StaleApprovalException(
                    "Cannot approve run: no previewed timetable entries were stored with this agent run.",
                    Map.of("status", "REJECTED_STALE", "reasons", List.of("Missing stored preview entries.")));
        }

        List<CourseOffering> offerings = offeringRepository.findBySection_Program_Department_IdAndSection_Semester_Id(deptId, semId);
        List<Room> allRooms = roomRepository.findAll();
        List<TimeSlot> allSlots = timeSlotRepository.findAllByOrderByDayOfWeekAscSlotIndexAsc();
        List<Faculty> allFaculty = facultyRepository.findAll();
        List<ElectiveGroup> electiveGroups = electiveGroupRepository.findByDepartment_IdAndSemester_Id(deptId, semId);
        List<EntrySlot> externalPublished = entrySlotRepository.findPublishedSlotsInSemesterExcluding(semId, null);

        Map<Long, CourseOffering> offMap = offerings.stream().collect(Collectors.toMap(CourseOffering::getId, o -> o));
        Map<Long, Room> roomMap = allRooms.stream().collect(Collectors.toMap(Room::getId, r -> r));
        Map<Long, TimeSlot> slotMap = allSlots.stream().collect(Collectors.toMap(TimeSlot::getId, s -> s));
        Map<Long, Faculty> facMap = allFaculty.stream().collect(Collectors.toMap(Faculty::getId, f -> f));
        Map<Long, ElectiveGroup> groupMap = electiveGroups.stream().collect(Collectors.toMap(ElectiveGroup::getId, g -> g));

        Map<Long, Set<Long>> unavailByFaculty = new HashMap<>();
        for (Faculty f : allFaculty) {
            Set<Long> unavail = availabilityRepository.findByFaculty_Id(f.getId()).stream()
                    .filter(a -> Boolean.FALSE.equals(a.getIsAvailable()))
                    .map(a -> a.getTimeSlot().getId())
                    .collect(Collectors.toSet());
            unavailByFaculty.put(f.getId(), unavail);
        }

        List<String> staleReasons = new ArrayList<>();
        Map<Long, Integer> sessionCountByOffering = new HashMap<>();
        Map<Long, Set<Long>> occupiedSlotsByOffering = new HashMap<>();
        List<TimetableEntry> candidateEntries = new ArrayList<>();
        List<EntrySlot> candidateSlots = new ArrayList<>();

        for (ScheduledEntryResult er : previewEntries) {
            CourseOffering co = offMap.get(er.getCourseOfferingId());
            if (co == null) {
                staleReasons.add("Course offering #" + er.getCourseOfferingId() + " no longer exists in this department/semester.");
                continue;
            }
            Room room = roomMap.get(er.getRoomId());
            if (room == null) {
                staleReasons.add("Room #" + er.getRoomId() + " no longer exists.");
                continue;
            }
            Faculty fac = er.getFacultyId() != null ? facMap.get(er.getFacultyId()) : co.getFaculty();
            if (fac == null || !fac.getId().equals(co.getFaculty().getId())) {
                staleReasons.add("Assigned faculty for " + co.getCourse().getCode() + " changed since preview.");
                continue;
            }
            TimeSlot startSlot = slotMap.get(er.getStartTimeSlotId());
            if (startSlot == null) {
                staleReasons.add("Start time slot #" + er.getStartTimeSlotId() + " no longer exists.");
                continue;
            }
            List<Long> occIds = er.getOccupiedTimeSlotIds();
            if (occIds == null || occIds.size() != co.getDurationSlots()) {
                staleReasons.add("Duration mismatch for " + co.getCourse().getCode() + ": expected "
                        + co.getDurationSlots() + " slot(s).");
                continue;
            }

            // Consecutive slots & faculty live availability check
            TimeSlot prev = null;
            List<TimeSlot> resolvedSlots = new ArrayList<>();
            boolean slotInvalid = false;
            for (Long sid : occIds) {
                TimeSlot ts = slotMap.get(sid);
                if (ts == null) {
                    staleReasons.add("Time slot #" + sid + " no longer exists.");
                    slotInvalid = true;
                    break;
                }
                if (Boolean.TRUE.equals(ts.getIsBreak())) {
                    staleReasons.add(co.getCourse().getCode() + " is scheduled during break slot #" + sid + ".");
                    slotInvalid = true;
                    break;
                }
                if (prev != null && (!prev.getDayOfWeek().equals(ts.getDayOfWeek())
                        || ts.getSlotIndex() != prev.getSlotIndex() + 1)) {
                    staleReasons.add("Non-consecutive slots for " + co.getCourse().getCode() + ".");
                    slotInvalid = true;
                    break;
                }
                if (unavailByFaculty.getOrDefault(fac.getId(), Set.of()).contains(sid)) {
                    staleReasons.add("Faculty " + fac.getUser().getFullName()
                            + " is now marked unavailable at slot #" + sid + " (" + ts.getLabel() + ").");
                    slotInvalid = true;
                }
                resolvedSlots.add(ts);
                prev = ts;
            }
            if (slotInvalid) {
                continue;
            }

            ElectiveGroup eg = er.getElectiveGroupId() != null ? groupMap.get(er.getElectiveGroupId()) : null;
            TimetableEntry candEntry = TimetableEntry.builder()
                    .courseOffering(co)
                    .room(room)
                    .startTimeSlot(startSlot)
                    .durationSlots(co.getDurationSlots())
                    .entryStatus("SCHEDULED")
                    .build();
            candidateEntries.add(candEntry);

            int order = 1;
            for (TimeSlot ts : resolvedSlots) {
                candidateSlots.add(EntrySlot.builder()
                        .timetableEntry(candEntry)
                        .timeSlot(ts)
                        .room(room)
                        .faculty(fac)
                        .section(co.getSection())
                        .electiveGroup(eg)
                        .slotOrder(order++)
                        .build());
                occupiedSlotsByOffering.computeIfAbsent(co.getId(), k -> new HashSet<>()).add(ts.getId());
            }
            sessionCountByOffering.merge(co.getId(), 1, Integer::sum);
        }

        // Verify exact sessions_per_week coverage for every current offering
        for (CourseOffering co : offerings) {
            int scheduled = sessionCountByOffering.getOrDefault(co.getId(), 0);
            if (scheduled != co.getSessionsPerWeek()) {
                staleReasons.add("Offering " + co.getCourse().getCode() + " (" + co.getSection().getName()
                        + ") requires " + co.getSessionsPerWeek() + " sessions/week, preview has " + scheduled + ".");
            }
        }

        // Verify parallel elective group synchronization
        for (ElectiveGroup eg : electiveGroups) {
            if (Boolean.TRUE.equals(eg.getMustBeParallel()) && eg.getOfferings().size() > 1) {
                List<CourseOffering> gOffs = new ArrayList<>(eg.getOfferings());
                Set<Long> refSlots = occupiedSlotsByOffering.getOrDefault(gOffs.get(0).getId(), Set.of());
                for (int i = 1; i < gOffs.size(); i++) {
                    Set<Long> otherSlots = occupiedSlotsByOffering.getOrDefault(gOffs.get(i).getId(), Set.of());
                    if (!refSlots.equals(otherSlots)) {
                        staleReasons.add("Parallel elective group " + eg.getCode() + " offerings are not synchronized.");
                    }
                }
            }
        }

        // Run full independent conflict validation including other PUBLISHED timetables in same semester & max_weekly_hours
        List<ConflictDetail> conflicts = conflictValidator.validate(
                candidateEntries,
                candidateSlots,
                new TimetableConflictValidator.ValidationContext(
                        externalPublished,
                        unavailByFaculty,
                        offerings,
                        electiveGroups,
                        true,
                        true
                ));
        for (ConflictDetail c : conflicts) {
            staleReasons.add("[" + c.getConflictType() + "] " + c.getMessage());
        }

        if (!staleReasons.isEmpty()) {
            throw new StaleApprovalException(
                    "Previewed timetable is stale or invalid against current live data ("
                            + staleReasons.size() + " issue(s)): " + String.join("; ", staleReasons),
                    Map.of("status", "REJECTED_STALE", "reasons", staleReasons));
        }

        // Persist the EXACT previewed entries without invoking the solver again
        String ttName = (name != null && !name.isBlank())
                ? name : dept.getCode() + " - " + sem.getName() + " Agent-Approved Timetable";

        Timetable tt = timetableRepository.save(Timetable.builder()
                .department(dept)
                .semester(sem)
                .name(ttName)
                .status("PENDING_APPROVAL")
                .solverStatus(String.valueOf(metadata.getOrDefault("solverStatus", "FEASIBLE")))
                .objectiveScore(toDouble(metadata.get("objectiveScore"), 0.0))
                .conflictCount(0)
                .roomUtilizationPct(toDouble(metadata.get("roomUtilizationPct"), 0.0))
                .activeRoomUtilizationPct(toDouble(metadata.get("activeRoomUtilizationPct"), 0.0))
                .facultyUtilizationPct(toDouble(metadata.get("facultyUtilizationPct"), 0.0))
                .facultyPreferenceSatisfactionPct(toDouble(metadata.get("facultyPreferenceSatisfactionPct"), 100.0))
                .createdBy(actor)
                .build());

        for (ScheduledEntryResult er : previewEntries) {
            CourseOffering co = offMap.get(er.getCourseOfferingId());
            Room room = roomMap.get(er.getRoomId());
            TimeSlot startSlot = slotMap.get(er.getStartTimeSlotId());
            ElectiveGroup eg = er.getElectiveGroupId() != null ? groupMap.get(er.getElectiveGroupId()) : null;

            TimetableEntry savedEntry = entryRepository.save(TimetableEntry.builder()
                    .timetable(tt)
                    .courseOffering(co)
                    .room(room)
                    .startTimeSlot(startSlot)
                    .durationSlots(co.getDurationSlots())
                    .entryStatus("SCHEDULED")
                    .build());

            int order = 1;
            for (Long sid : er.getOccupiedTimeSlotIds()) {
                entrySlotRepository.save(EntrySlot.builder()
                        .timetableEntry(savedEntry)
                        .timetable(tt)
                        .timeSlot(slotMap.get(sid))
                        .room(room)
                        .faculty(co.getFaculty())
                        .section(co.getSection())
                        .electiveGroup(eg)
                        .slotOrder(order++)
                        .build());
            }
        }

        int nextVer = versionRepository.countByTimetable_Id(tt.getId()) + 1;
        versionRepository.save(versionFactory.createSnapshot(tt, nextVer, "Approved exact agent preview snapshot", actor));
        eventPublisher.publishEvent(new TimetableEvent(this, tt, "GENERATED",
                "Exact agent-previewed timetable saved with 0 conflicts (validated against live DB and published semester schedules)."));

        List<String> warnings = metadata.get("warnings") instanceof List<?> raw
                ? raw.stream().map(Object::toString).toList() : List.of();
        return toDetailResponse(tt, warnings);
    }

    private void assertFeasibleSolverResponse(ScheduleEngineResponse engineRes) {
        if (!"OPTIMAL".equals(engineRes.getSolverStatus()) && !"FEASIBLE".equals(engineRes.getSolverStatus())) {
            throw new SchedulingException(
                    "Scheduling engine could not find a feasible timetable (" + engineRes.getSolverStatus() + ")",
                    Map.of(
                            "solverStatus", engineRes.getSolverStatus(),
                            "warnings", engineRes.getWarnings() != null ? engineRes.getWarnings() : List.of(),
                            "unscheduledSessions", engineRes.getUnscheduledSessions() != null ? engineRes.getUnscheduledSessions() : List.of()
                    )
            );
        }
    }

    private TimetableDetailResponse persistSolvedEntries(Timetable tt, ScheduleEngineResponse engineRes, User actor, String summary) {
        Long deptId = tt.getDepartment().getId();
        Long semId = tt.getSemester().getId();

        List<TimeSlot> allSlots = timeSlotRepository.findAllByOrderByDayOfWeekAscSlotIndexAsc();
        List<Room> allRooms = roomRepository.findAll();
        List<CourseOffering> offerings = offeringRepository.findBySection_Program_Department_IdAndSection_Semester_Id(deptId, semId);
        List<ElectiveGroup> electiveGroups = electiveGroupRepository.findByDepartment_IdAndSemester_Id(deptId, semId);
        List<EntrySlot> externalPublished = entrySlotRepository.findPublishedSlotsInSemesterExcluding(semId, tt.getId());

        Map<Long, CourseOffering> offMap = offerings.stream().collect(Collectors.toMap(CourseOffering::getId, o -> o));
        Map<Long, Room> roomMap = allRooms.stream().collect(Collectors.toMap(Room::getId, r -> r));
        Map<Long, TimeSlot> slotMap = allSlots.stream().collect(Collectors.toMap(TimeSlot::getId, s -> s));
        Map<Long, ElectiveGroup> groupMap = electiveGroups.stream().collect(Collectors.toMap(ElectiveGroup::getId, g -> g));

        List<TimetableEntry> savedEntries = new ArrayList<>();
        List<EntrySlot> savedSlots = new ArrayList<>();

        for (ScheduledEntryResult er : engineRes.getEntries()) {
            CourseOffering co = offMap.get(er.getCourseOfferingId());
            Room room = roomMap.get(er.getRoomId());
            TimeSlot startSlot = slotMap.get(er.getStartTimeSlotId());
            ElectiveGroup eg = er.getElectiveGroupId() != null ? groupMap.get(er.getElectiveGroupId()) : null;

            TimetableEntry entry = entryRepository.save(TimetableEntry.builder()
                    .timetable(tt)
                    .courseOffering(co)
                    .room(room)
                    .startTimeSlot(startSlot)
                    .durationSlots(er.getDurationSlots())
                    .entryStatus("SCHEDULED")
                    .build());
            savedEntries.add(entry);

            int order = 1;
            for (Long occSlotId : er.getOccupiedTimeSlotIds()) {
                EntrySlot es = entrySlotRepository.save(EntrySlot.builder()
                        .timetableEntry(entry)
                        .timetable(tt)
                        .timeSlot(slotMap.get(occSlotId))
                        .room(room)
                        .faculty(co.getFaculty())
                        .section(co.getSection())
                        .electiveGroup(eg)
                        .slotOrder(order++)
                        .build());
                savedSlots.add(es);
            }
        }

        List<ConflictDetail> independentConflicts = conflictValidator.validate(
                savedEntries,
                savedSlots,
                buildValidationContext(
                        tt.getDepartment().getId(),
                        tt.getSemester().getId(),
                        externalPublished,
                        offerings,
                        electiveGroups,
                        true,
                        true
                ));

        tt.setSolverStatus(engineRes.getSolverStatus());
        tt.setObjectiveScore(engineRes.getObjectiveScore());
        tt.setConflictCount(independentConflicts.size());
        tt.setRoomUtilizationPct(engineRes.getRoomUtilizationPct());
        tt.setActiveRoomUtilizationPct(engineRes.getActiveRoomUtilizationPct());
        tt.setFacultyUtilizationPct(engineRes.getFacultyUtilizationPct());
        tt.setFacultyPreferenceSatisfactionPct(engineRes.getFacultyPreferenceSatisfactionPct());
        tt.setStatus("PENDING_APPROVAL");
        timetableRepository.save(tt);

        int nextVer = versionRepository.countByTimetable_Id(tt.getId()) + 1;
        versionRepository.save(versionFactory.createSnapshot(tt, nextVer, summary, actor));

        eventPublisher.publishEvent(new TimetableEvent(this, tt, "GENERATED",
                "Timetable generated (" + tt.getSolverStatus() + ") with " + tt.getConflictCount()
                        + " conflicts and " + tt.getFacultyPreferenceSatisfactionPct() + "% faculty preference satisfaction."));

        return toDetailResponse(tt, engineRes.getWarnings());
    }

    @Transactional(readOnly = true)
    public List<ConflictDetail> getConflicts(Long timetableId) {
        Timetable tt = timetableRepository.findById(timetableId)
                .orElseThrow(() -> new ResourceNotFoundException("Timetable not found: " + timetableId));
        List<TimetableEntry> entries = entryRepository.findByTimetable_Id(timetableId);
        List<EntrySlot> slots = entrySlotRepository.findByTimetable_Id(timetableId);
        List<EntrySlot> externalPublished = entrySlotRepository.findPublishedSlotsInSemesterExcluding(
                tt.getSemester().getId(), timetableId);
        List<CourseOffering> offerings = offeringRepository.findBySection_Program_Department_IdAndSection_Semester_Id(
                tt.getDepartment().getId(), tt.getSemester().getId());
        List<ElectiveGroup> electiveGroups = electiveGroupRepository.findByDepartment_IdAndSemester_Id(
                tt.getDepartment().getId(), tt.getSemester().getId());
        return conflictValidator.validate(
                entries,
                slots,
                buildValidationContext(
                        tt.getDepartment().getId(),
                        tt.getSemester().getId(),
                        externalPublished,
                        offerings,
                        electiveGroups,
                        true,
                        true
                ));
    }

    public TimetableConflictValidator.ValidationContext buildValidationContext(
            Long departmentId,
            Long semesterId,
            List<EntrySlot> externalPublished,
            List<CourseOffering> expectedOfferings,
            List<ElectiveGroup> electiveGroups,
            boolean checkSessionCounts,
            boolean checkFacultyQualification) {
        Map<Long, Set<Long>> unavailByFaculty = new HashMap<>();
        for (FacultyAvailability fa : availabilityRepository.findAll()) {
            if (Boolean.FALSE.equals(fa.getIsAvailable())) {
                unavailByFaculty.computeIfAbsent(fa.getFaculty().getId(), k -> new HashSet<>())
                        .add(fa.getTimeSlot().getId());
            }
        }
        List<CourseOffering> scopedOfferings = expectedOfferings != null
                ? expectedOfferings
                : offeringRepository.findBySection_Program_Department_IdAndSection_Semester_Id(departmentId, semesterId);
        List<ElectiveGroup> scopedGroups = electiveGroups != null
                ? electiveGroups
                : electiveGroupRepository.findByDepartment_IdAndSemester_Id(departmentId, semesterId);
        return new TimetableConflictValidator.ValidationContext(
                externalPublished != null ? externalPublished : List.of(),
                unavailByFaculty,
                scopedOfferings,
                scopedGroups,
                checkSessionCounts,
                checkFacultyQualification
        );
    }

    @Transactional(readOnly = true)
    public StatisticsResponse getStatistics(Long timetableId) {
        Timetable tt = timetableRepository.findById(timetableId)
                .orElseThrow(() -> new ResourceNotFoundException("Timetable not found"));
        List<EntrySlot> slots = entrySlotRepository.findByTimetable_Id(timetableId);
        long totalTeachingSlots = timeSlotRepository.findAll().stream().filter(s -> !Boolean.TRUE.equals(s.getIsBreak())).count();

        Map<String, Long> roomCounts = slots.stream()
                .collect(Collectors.groupingBy(es -> es.getRoom().getRoomNumber(), Collectors.counting()));
        List<Map<String, Object>> roomBreakdown = roomCounts.entrySet().stream()
                .map(e -> Map.<String, Object>of(
                        "room", e.getKey(),
                        "occupiedSlots", e.getValue(),
                        "utilizationPct", Math.round(10000.0 * e.getValue() / Math.max(1, totalTeachingSlots)) / 100.0
                )).toList();

        Map<String, Long> facCounts = slots.stream()
                .collect(Collectors.groupingBy(es -> es.getFaculty().getUser().getFullName(), Collectors.counting()));
        List<Map<String, Object>> facWorkload = facCounts.entrySet().stream()
                .map(e -> Map.<String, Object>of("faculty", e.getKey(), "weeklyHours", e.getValue()))
                .toList();

        return StatisticsResponse.builder()
                .timetableId(tt.getId())
                .roomUtilizationPct(tt.getRoomUtilizationPct())
                .activeRoomUtilizationPct(tt.getActiveRoomUtilizationPct())
                .facultyUtilizationPct(tt.getFacultyUtilizationPct())
                .facultyPreferenceSatisfactionPct(tt.getFacultyPreferenceSatisfactionPct())
                .totalEntries(entryRepository.findByTimetable_Id(timetableId).size())
                .conflictCount(tt.getConflictCount())
                .objectiveScore(tt.getObjectiveScore())
                .roomBreakdown(roomBreakdown)
                .facultyWorkload(facWorkload)
                .build();
    }

    @Transactional
    public Timetable review(Long timetableId, ReviewRequest req, String actorEmail) {
        Timetable tt = timetableRepository.findById(timetableId)
                .orElseThrow(() -> new ResourceNotFoundException("Timetable not found"));
        User actor = userRepository.findByEmail(actorEmail).orElse(null);
        departmentAccessGuard.assertCanAccessDepartment(actor, tt.getDepartment().getId());

        if ("APPROVE".equalsIgnoreCase(req.getAction())) {
            tt.setStatus("APPROVED");
            tt.setApprovedBy(actor);
        } else {
            tt.setStatus("REJECTED");
        }
        tt.setReviewComments(req.getComments());
        Timetable saved = timetableRepository.save(tt);

        int nextVer = versionRepository.countByTimetable_Id(tt.getId()) + 1;
        versionRepository.save(versionFactory.createSnapshot(saved, nextVer, "HOD " + req.getAction() + ": " + req.getComments(), actor));
        eventPublisher.publishEvent(new TimetableEvent(this, saved, saved.getStatus(),
                "HOD marked timetable as " + saved.getStatus() + ". Comments: " + req.getComments()));
        return saved;
    }

    @Transactional
    public Timetable publish(Long timetableId, String actorEmail) {
        Timetable tt = timetableRepository.findById(timetableId)
                .orElseThrow(() -> new ResourceNotFoundException("Timetable not found"));
        List<ConflictDetail> liveConflicts = getConflicts(timetableId);
        if (!liveConflicts.isEmpty()) {
            throw new IllegalArgumentException(
                    "Cannot publish a timetable with unresolved conflicts (" + liveConflicts.size() + " found).");
        }
        User actor = userRepository.findByEmail(actorEmail).orElse(null);
        tt.setConflictCount(0);
        tt.setStatus("PUBLISHED");
        tt.setPublishedAt(LocalDateTime.now());
        Timetable saved = timetableRepository.save(tt);

        int nextVer = versionRepository.countByTimetable_Id(tt.getId()) + 1;
        versionRepository.save(versionFactory.createSnapshot(saved, nextVer, "Published timetable", actor));
        eventPublisher.publishEvent(new TimetableEvent(this, saved, "PUBLISHED",
                "Timetable '" + saved.getName() + "' is now published and visible to faculty and students."));
        return saved;
    }

    @Transactional
    public void reportConflict(ConflictReportRequest req, String reporterEmail) {
        Timetable tt = timetableRepository.findById(req.getTimetableId())
                .orElseThrow(() -> new ResourceNotFoundException("Timetable not found"));
        eventPublisher.publishEvent(new TimetableEvent(this, tt, "CONFLICT_REPORTED",
                "Reported by " + reporterEmail + ": " + req.getMessage()));
    }

    private <T> T inWriteTx(Supplier<T> work) {
        if (transactionTemplate == null) {
            return work.get();
        }
        return transactionTemplate.execute(status -> work.get());
    }

    private double toDouble(Object val, double defaultVal) {
        if (val == null) return defaultVal;
        try {
            return Double.parseDouble(val.toString());
        } catch (Exception ignored) {
            return defaultVal;
        }
    }

    private TimetableDetailResponse toDetailResponse(Timetable tt, List<String> warnings) {
        List<TimetableEntry> entries = entryRepository.findByTimetable_Id(tt.getId());
        List<EntrySlot> allEntrySlots = entrySlotRepository.findByTimetable_Id(tt.getId());
        Map<Long, List<EntrySlot>> slotsByEntry = allEntrySlots.stream()
                .collect(Collectors.groupingBy(es -> es.getTimetableEntry().getId()));

        List<EntryView> views = entries.stream().map(e -> {
            CourseOffering co = e.getCourseOffering();
            TimeSlot st = e.getStartTimeSlot();
            List<EntrySlot> entrySlotList = slotsByEntry.getOrDefault(e.getId(), List.of());
            Faculty activeFac = entrySlotList.isEmpty() ? co.getFaculty() : entrySlotList.get(0).getFaculty();
            Long egId = entrySlotList.isEmpty() || entrySlotList.get(0).getElectiveGroup() == null
                    ? null : entrySlotList.get(0).getElectiveGroup().getId();
            return EntryView.builder()
                    .entryId(e.getId())
                    .courseOfferingId(co.getId())
                    .courseCode(co.getCourse().getCode())
                    .courseTitle(co.getCourse().getTitle())
                    .sessionType(co.getSessionType())
                    .facultyId(activeFac.getId())
                    .facultyName(activeFac.getUser().getFullName())
                    .sectionId(co.getSection().getId())
                    .sectionName(co.getSection().getName())
                    .roomId(e.getRoom().getId())
                    .roomNumber(e.getRoom().getRoomNumber())
                    .building(e.getRoom().getBuilding())
                    .startTimeSlotId(st.getId())
                    .dayOfWeek(st.getDayOfWeek())
                    .slotIndex(st.getSlotIndex())
                    .startTime(st.getStartTime().toString())
                    .endTime(st.getEndTime().toString())
                    .durationSlots(e.getDurationSlots())
                    .occupiedSlotIds(entrySlotList.stream().map(es -> es.getTimeSlot().getId()).toList())
                    .electiveGroupId(egId)
                    .build();
        }).toList();

        return TimetableDetailResponse.builder()
                .id(tt.getId())
                .name(tt.getName())
                .departmentId(tt.getDepartment().getId())
                .departmentName(tt.getDepartment().getName())
                .semesterId(tt.getSemester().getId())
                .semesterName(tt.getSemester().getName())
                .status(tt.getStatus())
                .solverStatus(tt.getSolverStatus())
                .objectiveScore(tt.getObjectiveScore())
                .conflictCount(tt.getConflictCount())
                .roomUtilizationPct(tt.getRoomUtilizationPct())
                .activeRoomUtilizationPct(tt.getActiveRoomUtilizationPct())
                .facultyUtilizationPct(tt.getFacultyUtilizationPct())
                .facultyPreferenceSatisfactionPct(tt.getFacultyPreferenceSatisfactionPct())
                .reviewComments(tt.getReviewComments())
                .entries(views)
                .warnings(warnings != null ? warnings : List.of())
                .build();
    }
}

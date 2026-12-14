package com.university.timetable_system.service;

import com.university.timetable_system.dto.SchedulerDtos.*;
import com.university.timetable_system.dto.TimetableDtos.*;
import com.university.timetable_system.entity.*;
import com.university.timetable_system.exception.ResourceNotFoundException;
import com.university.timetable_system.exception.SchedulingException;
import com.university.timetable_system.observer.TimetableEvent;
import com.university.timetable_system.repository.*;
import com.university.timetable_system.service.factory.TimetableVersionFactory;
import com.university.timetable_system.service.strategy.SchedulingStrategy;
import com.university.timetable_system.validation.TimetableConflictValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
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

    public List<Timetable> listAll() {
        return timetableRepository.findAllByOrderByCreatedAtDesc();
    }

    public TimetableDetailResponse getDetail(Long id) {
        Timetable tt = timetableRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Timetable not found: " + id));
        return toDetailResponse(tt, List.of());
    }

    @Transactional
    public TimetableDetailResponse generate(GenerateRequest req, String actorEmail) {
        Department dept = departmentRepository.findById(req.getDepartmentId())
                .orElseThrow(() -> new ResourceNotFoundException("Department not found"));
        Semester sem = semesterRepository.findById(req.getSemesterId())
                .orElseThrow(() -> new ResourceNotFoundException("Semester not found"));
        User actor = userRepository.findByEmail(actorEmail).orElse(null);

        String ttName = (req.getName() != null && !req.getName().isBlank())
                ? req.getName()
                : dept.getCode() + " - " + sem.getName() + " Timetable";

        Timetable tt = timetableRepository.save(Timetable.builder()
                .department(dept)
                .semester(sem)
                .name(ttName)
                .status("DRAFT")
                .createdBy(actor)
                .build());

        return runSolverAndPersist(tt, req.getTimeLimitSeconds(), actor, "Initial automatic generation");
    }

    @Transactional
    public TimetableDetailResponse regenerate(Long timetableId, Integer timeLimitSeconds, String actorEmail) {
        Timetable tt = timetableRepository.findById(timetableId)
                .orElseThrow(() -> new ResourceNotFoundException("Timetable not found: " + timetableId));
        User actor = userRepository.findByEmail(actorEmail).orElse(null);

        entrySlotRepository.deleteByTimetable_Id(timetableId);
        entryRepository.deleteByTimetable_Id(timetableId);
        entrySlotRepository.flush();
        entryRepository.flush();

        tt.setStatus("DRAFT");
        tt.setReviewComments(null);
        return runSolverAndPersist(tt, timeLimitSeconds != null ? timeLimitSeconds : 30, actor, "Regenerated timetable");
    }

    public ScheduleEngineRequest buildEngineContext(Timetable tt, Integer timeLimitSeconds, boolean includeAllFaculty) {
        Long deptId = tt.getDepartment().getId();
        Long semId = tt.getSemester().getId();

        List<TimeSlot> allSlots = timeSlotRepository.findAllByOrderByDayOfWeekAscSlotIndexAsc();
        List<Room> allRooms = roomRepository.findAll();
        List<Section> sections = sectionRepository.findByProgram_Department_IdAndSemester_Id(deptId, semId);
        List<Faculty> facultyList = includeAllFaculty ? facultyRepository.findAll() : facultyRepository.findByDepartment_Id(deptId);
        List<CourseOffering> offerings = offeringRepository.findBySection_Program_Department_IdAndSection_Semester_Id(deptId, semId);
        List<ElectiveGroup> electiveGroups = electiveGroupRepository.findByDepartment_IdAndSemester_Id(deptId, semId);
        List<SchedulingConstraint> constraints = constraintRepository.findByDepartment_IdOrDepartmentIsNull(deptId);

        Map<Long, Long> offeringToGroupId = new HashMap<>();
        for (ElectiveGroup eg : electiveGroups) {
            for (CourseOffering co : eg.getOfferings()) {
                offeringToGroupId.put(co.getId(), eg.getId());
            }
        }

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
                .build();
    }

    private TimetableDetailResponse runSolverAndPersist(Timetable tt, Integer timeLimitSeconds, User actor, String summary) {
        Long deptId = tt.getDepartment().getId();
        Long semId = tt.getSemester().getId();

        List<TimeSlot> allSlots = timeSlotRepository.findAllByOrderByDayOfWeekAscSlotIndexAsc();
        List<Room> allRooms = roomRepository.findAll();
        List<CourseOffering> offerings = offeringRepository.findBySection_Program_Department_IdAndSection_Semester_Id(deptId, semId);
        List<ElectiveGroup> electiveGroups = electiveGroupRepository.findByDepartment_IdAndSemester_Id(deptId, semId);

        if (offerings.isEmpty()) {
            throw new SchedulingException("No course offerings found for department " + tt.getDepartment().getCode()
                    + " and semester " + tt.getSemester().getName(), Map.of("departmentId", deptId, "semesterId", semId));
        }

        ScheduleEngineRequest engineReq = buildEngineContext(tt, timeLimitSeconds, false);
        ScheduleEngineResponse engineRes = schedulingStrategy.solve(engineReq);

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

        List<ConflictDetail> independentConflicts = conflictValidator.validate(savedEntries, savedSlots);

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

    public List<ConflictDetail> getConflicts(Long timetableId) {
        List<TimetableEntry> entries = entryRepository.findByTimetable_Id(timetableId);
        List<EntrySlot> slots = entrySlotRepository.findByTimetable_Id(timetableId);
        return conflictValidator.validate(entries, slots);
    }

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
        if (tt.getConflictCount() != null && tt.getConflictCount() > 0) {
            throw new IllegalArgumentException("Cannot publish a timetable with unresolved conflicts.");
        }
        User actor = userRepository.findByEmail(actorEmail).orElse(null);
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

    private TimetableDetailResponse toDetailResponse(Timetable tt, List<String> warnings) {
        List<TimetableEntry> entries = entryRepository.findByTimetable_Id(tt.getId());
        List<EntrySlot> allEntrySlots = entrySlotRepository.findByTimetable_Id(tt.getId());
        Map<Long, List<EntrySlot>> slotsByEntry = allEntrySlots.stream()
                .collect(Collectors.groupingBy(es -> es.getTimetableEntry().getId()));

        List<EntryView> views = entries.stream().map(e -> {
            CourseOffering co = e.getCourseOffering();
            TimeSlot st = e.getStartTimeSlot();
            List<EntrySlot> entrySlotList = slotsByEntry.getOrDefault(e.getId(), List.of());
            // Use active faculty from entry_slots (reflects dynamic substitutions!)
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

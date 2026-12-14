package com.university.timetable_system.service;

import com.university.timetable_system.dto.SchedulerDtos.*;
import com.university.timetable_system.dto.TimetableDtos.*;
import com.university.timetable_system.entity.*;
import com.university.timetable_system.exception.ResourceNotFoundException;
import com.university.timetable_system.exception.SchedulingException;
import com.university.timetable_system.observer.TimetableEvent;
import com.university.timetable_system.repository.*;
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
    private final RoomRepository roomRepository;
    private final TimeSlotRepository timeSlotRepository;
    private final UserRepository userRepository;
    private final ReallocationRequestRepository reallocationRepository;
    private final TimetableService timetableService;
    private final TimetableConflictValidator conflictValidator;
    private final ApplicationEventPublisher eventPublisher;
    private final RestTemplate restTemplate;

    @Value("${app.scheduler.base-url}")
    private String schedulerBaseUrl;

    @SuppressWarnings("unchecked")
    public Map<String, Object> recommend(Long timetableId, ReallocateTriggerRequest req) {
        Timetable tt = timetableRepository.findById(timetableId)
                .orElseThrow(() -> new ResourceNotFoundException("Timetable not found: " + timetableId));

        // Include ALL university faculty so cross-department qualified substitutes can be recommended
        ScheduleEngineRequest ctx = timetableService.buildEngineContext(tt, 10, true);
        List<TimetableEntry> entries = entryRepository.findByTimetable_Id(timetableId);
        List<EntrySlot> allSlots = entrySlotRepository.findByTimetable_Id(timetableId);
        Map<Long, List<EntrySlot>> byEntry = allSlots.stream()
                .collect(Collectors.groupingBy(es -> es.getTimetableEntry().getId()));

        List<ScheduledEntryResult> currentEntries = entries.stream().map(e -> {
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

    @Transactional
    public ReallocationRequestEntity apply(Long timetableId, ReallocateApplyRequest req, String actorEmail) {
        Timetable tt = timetableRepository.findById(timetableId)
                .orElseThrow(() -> new ResourceNotFoundException("Timetable not found"));
        TimetableEntry entry = entryRepository.findById(req.getEntryId())
                .orElseThrow(() -> new ResourceNotFoundException("Timetable entry not found"));
        User actor = userRepository.findByEmail(actorEmail).orElse(null);

        List<EntrySlot> existingSlots = entrySlotRepository.findByTimetableEntry_Id(entry.getId());
        Faculty origFaculty = existingSlots.isEmpty() ? entry.getCourseOffering().getFaculty() : existingSlots.get(0).getFaculty();
        Room origRoom = entry.getRoom();
        TimeSlot origStart = entry.getStartTimeSlot();
        ElectiveGroup eg = existingSlots.isEmpty() ? null : existingSlots.get(0).getElectiveGroup();

        Faculty newFaculty = req.getSubstituteFacultyId() != null
                ? facultyRepository.findById(req.getSubstituteFacultyId()).orElse(origFaculty)
                : origFaculty;
        Room newRoom = req.getAlternateRoomId() != null
                ? roomRepository.findById(req.getAlternateRoomId()).orElse(origRoom)
                : origRoom;
        TimeSlot newStart = req.getNewStartSlotId() != null
                ? timeSlotRepository.findById(req.getNewStartSlotId()).orElse(origStart)
                : origStart;

        List<Long> newSlotIds = (req.getNewOccupiedSlotIds() != null && !req.getNewOccupiedSlotIds().isEmpty())
                ? req.getNewOccupiedSlotIds()
                : existingSlots.stream().map(es -> es.getTimeSlot().getId()).toList();

        // Atomically replace entry & occupied entry_slots
        entry.setRoom(newRoom);
        entry.setStartTimeSlot(newStart);
        entryRepository.save(entry);

        entrySlotRepository.deleteByTimetableEntry_Id(entry.getId());
        entrySlotRepository.flush();

        int order = 1;
        for (Long sid : newSlotIds) {
            TimeSlot ts = timeSlotRepository.findById(sid)
                    .orElseThrow(() -> new ResourceNotFoundException("TimeSlot not found: " + sid));
            entrySlotRepository.save(EntrySlot.builder()
                    .timetableEntry(entry)
                    .timetable(tt)
                    .timeSlot(ts)
                    .room(newRoom)
                    .faculty(newFaculty)
                    .section(entry.getCourseOffering().getSection())
                    .electiveGroup(eg)
                    .slotOrder(order++)
                    .build());
        }

        // Re-validate zero conflicts independently
        List<ConflictDetail> conflicts = conflictValidator.validate(
                entryRepository.findByTimetable_Id(timetableId),
                entrySlotRepository.findByTimetable_Id(timetableId)
        );
        if (!conflicts.isEmpty()) {
            throw new SchedulingException("Reallocation aborted: would introduce conflicts", Map.of("conflicts", conflicts));
        }

        ReallocationRequestEntity log = reallocationRepository.save(ReallocationRequestEntity.builder()
                .timetable(tt)
                .timetableEntry(entry)
                .disruptionType(req.getDisruptionType())
                .reason(req.getReason())
                .originalFaculty(origFaculty)
                .substituteFaculty(newFaculty)
                .originalRoom(origRoom)
                .alternateRoom(newRoom)
                .originalStartSlot(origStart)
                .newStartSlot(newStart)
                .strategyApplied(req.getStrategy())
                .responseTimeMs(req.getResponseTimeMs() != null ? req.getResponseTimeMs() : 0.0)
                .status("APPLIED")
                .requestedBy(actor)
                .build());

        eventPublisher.publishEvent(new TimetableEvent(this, tt, "PUBLISHED",
                "Dynamic Reallocation (" + req.getStrategy() + ") applied for "
                        + entry.getCourseOffering().getCourse().getCode()
                        + ": Faculty=" + newFaculty.getUser().getFullName()
                        + ", Room=" + newRoom.getRoomNumber()));

        return log;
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
}

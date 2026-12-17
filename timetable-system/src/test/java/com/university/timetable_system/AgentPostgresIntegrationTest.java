package com.university.timetable_system;

import com.university.timetable_system.dto.SchedulerDtos.ScheduleEngineRequest;
import com.university.timetable_system.dto.TimetableDtos.ReallocateApplyRequest;
import com.university.timetable_system.dto.TimetableDtos.TimetableDetailResponse;
import com.university.timetable_system.entity.*;
import com.university.timetable_system.exception.SchedulingException;
import com.university.timetable_system.exception.StaleApprovalException;
import com.university.timetable_system.repository.*;
import com.university.timetable_system.service.AgentService;
import com.university.timetable_system.service.ReallocationService;
import com.university.timetable_system.service.TimetableService;
import com.university.timetable_system.service.strategy.SchedulingStrategy;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.RestTemplate;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Integration tests running against real PostgreSQL (with Flyway V1-V6) verifying:
 * 1. V6 chk_agent_status allows NEEDS_CLARIFICATION persisted through AgentService.
 * 2. GENERATE_TIMETABLE approval saves exact previewed entries WITHOUT calling the solver again,
 *    and rejects as REJECTED_STALE when live data changes before approval.
 * 3. Batch leave recovery checks substitutes & rooms against OTHER PUBLISHED timetables in the same semester
 *    (both when proposing and when approving) and applies all valid replacements in one atomic transaction.
 */
@SpringBootTest
class AgentPostgresIntegrationTest {

    @Autowired private AgentService agentService;
    @Autowired private TimetableService timetableService;
    @Autowired private ReallocationService reallocationService;
    @Autowired private AgentAuditLogRepository auditLogRepository;
    @Autowired private TimetableRepository timetableRepository;
    @Autowired private TimetableEntryRepository entryRepository;
    @Autowired private EntrySlotRepository entrySlotRepository;
    @Autowired private ReallocationRequestRepository reallocationRepository;
    @Autowired private DepartmentRepository departmentRepository;
    @Autowired private SemesterRepository semesterRepository;
    @Autowired private CourseOfferingRepository offeringRepository;
    @Autowired private ElectiveGroupRepository electiveGroupRepository;
    @Autowired private FacultyRepository facultyRepository;
    @Autowired private FacultyAvailabilityRepository availabilityRepository;
    @Autowired private RoomRepository roomRepository;
    @Autowired private TimeSlotRepository timeSlotRepository;
    @Autowired private UserRepository userRepository;

    @MockitoBean private RestTemplate restTemplate;
    @MockitoBean private SchedulingStrategy schedulingStrategy;

    @Test
    void clarificationResponsePersistedToRealPostgres() {
        String runId = "AGT-CLAR-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        try {
            Map<String, Object> fakeEngineResp = new LinkedHashMap<>();
            fakeEngineResp.put("run_id", runId);
            fakeEngineResp.put("workflow_type", "DISRUPTION_RECOVERY");
            fakeEngineResp.put("execution_mode", "fallback_keyword");
            fakeEngineResp.put("status", "NEEDS_CLARIFICATION");
            fakeEngineResp.put("total_duration_ms", 4.2);
            fakeEngineResp.put("clarification_question", "I could not identify a matching faculty member. Which faculty member is on leave?");
            fakeEngineResp.put("clarification_options", List.of("Prof. Vikram Sharma", "Dr. Kavitha Iyer"));
            fakeEngineResp.put("final_summary", "I could not identify a matching faculty member. Which faculty member is on leave?");
            fakeEngineResp.put("plan", List.of("Request clarification from user"));
            fakeEngineResp.put("steps", List.of());
            fakeEngineResp.put("guardrail_checks", List.of());

            when(restTemplate.postForObject(contains("/api/v1/agent/execute"), any(), eq(Map.class)))
                    .thenReturn(fakeEngineResp);

            Map<String, Object> res = agentService.execute(
                    Map.of(
                            "prompt", "Dr. Unknown Ghost is on leave on Monday.",
                            "departmentId", 1L,
                            "semesterId", 1L
                    ),
                    "admin@university.edu"
            );

            assertEquals("NEEDS_CLARIFICATION", res.get("status"));

            AgentAuditLog saved = auditLogRepository.findByRunId(runId)
                    .orElseThrow(() -> new AssertionError("Expected clarification audit row in PostgreSQL"));
            assertEquals("NEEDS_CLARIFICATION", saved.getStatus());
            assertEquals(1L, saved.getDepartmentId());
            assertEquals("fallback_keyword", saved.getExecutionMode());
            assertTrue(saved.getClarificationQuestion().contains("Which faculty member is on leave?"));
            assertTrue(saved.getClarificationOptions().contains("Prof. Vikram Sharma"));
            assertNull(saved.getProposedActionType());
        } finally {
            auditLogRepository.findByRunId(runId).ifPresent(auditLogRepository::delete);
        }
    }

    @Test
    void stepLimitReachedInLlmModePersistedToRealPostgres() {
        String runId = "AGT-STEP-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        try {
            Map<String, Object> fakeResp = new LinkedHashMap<>();
            fakeResp.put("run_id", runId);
            fakeResp.put("workflow_type", "AUTO");
            fakeResp.put("execution_mode", "llm_tool_calling");
            fakeResp.put("tool_steps_used", 8);
            fakeResp.put("status", "STEP_LIMIT_REACHED");
            fakeResp.put("total_duration_ms", 19.5);
            fakeResp.put("final_summary", "Agent halted in code after reaching 8/8 tool steps.");
            fakeResp.put("plan", List.of());
            fakeResp.put("steps", List.of());
            fakeResp.put("guardrail_checks", List.of());

            when(restTemplate.postForObject(contains("/api/v1/agent/execute"), any(), eq(Map.class)))
                    .thenReturn(fakeResp);

            agentService.execute(
                    Map.of("prompt", "Loop check", "departmentId", 1L, "semesterId", 1L),
                    "admin@university.edu"
            );

            AgentAuditLog saved = auditLogRepository.findByRunId(runId).orElseThrow();
            assertEquals("STEP_LIMIT_REACHED", saved.getStatus());
            assertEquals("llm_tool_calling", saved.getExecutionMode());
            assertNull(saved.getProposedActionType());
        } finally {
            auditLogRepository.findByRunId(runId).ifPresent(auditLogRepository::delete);
        }
    }

    @Test
    void approvePreviewedTimetableSavesExactEntriesWithoutCallingSolver_andRejectsWhenStale() {
        String runOk = "AGT-PREV-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String runStale = "AGT-STAL-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Long createdTimetableId = null;
        FacultyAvailability tempUnavail = null;

        try {
            // Pick teaching slots not currently occupied by any existing PUBLISHED timetable in Semester 1
            List<EntrySlot> existingPub = entrySlotRepository.findPublishedSlotsInSemesterExcluding(1L, null);
            Set<Long> extBusySlots = new HashSet<>();
            for (EntrySlot es : existingPub) {
                extBusySlots.add(es.getTimeSlot().getId());
            }

            // Pick a free lecture room (LH-101 id=1, cap 70 >= 55, has feature 1) and free lab (CS-LAB1 id=9, cap 65, has feature 3)
            List<TimeSlot> teaching = timeSlotRepository.findAllByOrderByDayOfWeekAscSlotIndexAsc().stream()
                    .filter(s -> !Boolean.TRUE.equals(s.getIsBreak()))
                    .filter(s -> !extBusySlots.contains(s.getId()))
                    .filter(s -> !s.getId().equals(36L)) // Faculty 1 unavailable at slot 36 in V2 seed
                    .toList();

            // Find 1 consecutive 2-slot lab window and 6 distinct 1-slot lecture slots
            Long labS1 = null;
            Long labS2 = null;
            for (int i = 0; i < teaching.size() - 1; i++) {
                TimeSlot a = teaching.get(i);
                TimeSlot b = teaching.get(i + 1);
                if (a.getDayOfWeek().equals(b.getDayOfWeek()) && b.getSlotIndex() == a.getSlotIndex() + 1) {
                    labS1 = a.getId();
                    labS2 = b.getId();
                    break;
                }
            }
            assertNotNull(labS1, "Expected at least one consecutive 2-slot window free in Semester 1");
            final Long chosenLabS1 = labS1;
            final Long chosenLabS2 = labS2;
            List<Long> lectureSlots = teaching.stream()
                    .map(TimeSlot::getId)
                    .filter(id -> !id.equals(chosenLabS1) && !id.equals(chosenLabS2))
                    .limit(6)
                    .toList();
            assertEquals(6, lectureSlots.size());

            // CSE Semester 1 offerings: #1 (3x1h fac=1), #2 (1x2h lab fac=3), #3 (3x1h fac=2)
            List<Map<String, Object>> previewEntries = List.of(
                    entryMap(1L, 1L, lectureSlots.get(0), List.of(lectureSlots.get(0)), 1, 1L, 1L),
                    entryMap(1L, 1L, lectureSlots.get(1), List.of(lectureSlots.get(1)), 1, 1L, 1L),
                    entryMap(1L, 1L, lectureSlots.get(2), List.of(lectureSlots.get(2)), 1, 1L, 1L),
                    entryMap(2L, 9L, chosenLabS1, List.of(chosenLabS1, chosenLabS2), 2, 3L, 1L),
                    entryMap(3L, 1L, lectureSlots.get(3), List.of(lectureSlots.get(3)), 1, 2L, 1L),
                    entryMap(3L, 1L, lectureSlots.get(4), List.of(lectureSlots.get(4)), 1, 2L, 1L),
                    entryMap(3L, 1L, lectureSlots.get(5), List.of(lectureSlots.get(5)), 1, 2L, 1L)
            );

            // Part A: Approve exact previewed entries -> must persist exact entries WITHOUT calling schedulingStrategy
            Map<String, Object> proposedAction = new LinkedHashMap<>();
            proposedAction.put("action_type", "GENERATE_TIMETABLE");
            proposedAction.put("requires_human_approval", true);
            proposedAction.put("impact_summary", "Persist exact previewed CSE Sem-1 timetable");
            proposedAction.put("payload", Map.of(
                    "departmentId", 1L,
                    "semesterId", 1L,
                    "name", "Test Exact Preview " + runOk,
                    "solverStatus", "OPTIMAL",
                    "objectiveScore", 42.0,
                    "roomUtilizationPct", 15.0,
                    "activeRoomUtilizationPct", 30.0,
                    "facultyUtilizationPct", 20.0,
                    "facultyPreferenceSatisfactionPct", 95.0
            ));
            proposedAction.put("preview_entries", previewEntries);

            when(restTemplate.postForObject(contains("/api/v1/agent/execute"), any(), eq(Map.class)))
                    .thenReturn(Map.of(
                            "run_id", runOk,
                            "workflow_type", "OPTIMIZE_AND_AUDIT",
                            "execution_mode", "fallback_keyword",
                            "status", "AWAITING_HUMAN_APPROVAL",
                            "total_duration_ms", 12.0,
                            "final_summary", "Preview ready",
                            "proposed_action", proposedAction
                    ));

            agentService.execute(Map.of("prompt", "Generate CSE Sem 1", "departmentId", 1L, "semesterId", 1L), "admin@university.edu");
            Map<String, Object> approveRes = agentService.approveRun(runOk, "Approved exact preview", "admin@university.edu");

            assertEquals("EXECUTED", approveRes.get("status"));
            verifyNoInteractions(schedulingStrategy);

            TimetableDetailResponse created = (TimetableDetailResponse) approveRes.get("result");
            createdTimetableId = created.getId();
            assertEquals(7, created.getEntries().size());
            Set<String> savedTriples = new HashSet<>();
            created.getEntries().forEach(ev -> savedTriples.add(ev.getCourseOfferingId() + ":" + ev.getRoomId() + ":" + ev.getStartTimeSlotId()));
            assertTrue(savedTriples.contains("1:1:" + lectureSlots.get(0)));
            assertTrue(savedTriples.contains("2:9:" + chosenLabS1));
            assertTrue(savedTriples.contains("3:1:" + lectureSlots.get(5)));

            // Part B: Now create a second preview, then make Faculty #1 unavailable at lectureSlots.get(0) BEFORE approval
            when(restTemplate.postForObject(contains("/api/v1/agent/execute"), any(), eq(Map.class)))
                    .thenReturn(Map.of(
                            "run_id", runStale,
                            "workflow_type", "OPTIMIZE_AND_AUDIT",
                            "execution_mode", "fallback_keyword",
                            "status", "AWAITING_HUMAN_APPROVAL",
                            "total_duration_ms", 12.0,
                            "final_summary", "Preview ready",
                            "proposed_action", proposedAction
                    ));

            agentService.execute(Map.of("prompt", "Generate CSE Sem 1 again", "departmentId", 1L, "semesterId", 1L), "admin@university.edu");

            long countBeforeStale = timetableRepository.count();
            Faculty fac1 = facultyRepository.findById(1L).orElseThrow();
            TimeSlot conflictingSlot = timeSlotRepository.findById(lectureSlots.get(0)).orElseThrow();
            tempUnavail = availabilityRepository.save(FacultyAvailability.builder()
                    .faculty(fac1)
                    .timeSlot(conflictingSlot)
                    .isAvailable(false)
                    .reason("Sudden conflict added before approval")
                    .build());

            StaleApprovalException ex = assertThrows(StaleApprovalException.class,
                    () -> agentService.approveRun(runStale, "Try approving stale preview", "admin@university.edu"));
            assertTrue(ex.getMessage().toLowerCase().contains("unavailable"));
            assertEquals(countBeforeStale, timetableRepository.count(), "Stale approval must not create any timetable");

            AgentAuditLog staleLog = auditLogRepository.findByRunId(runStale).orElseThrow();
            assertEquals("REJECTED_STALE", staleLog.getStatus());
            assertEquals("REJECTED_STALE", staleLog.getHumanDecision());
            verifyNoInteractions(schedulingStrategy);
        } finally {
            if (tempUnavail != null) availabilityRepository.delete(tempUnavail);
            if (createdTimetableId != null) timetableRepository.deleteById(createdTimetableId);
            auditLogRepository.findByRunId(runOk).ifPresent(auditLogRepository::delete);
            auditLogRepository.findByRunId(runStale).ifPresent(auditLogRepository::delete);
        }
    }

    @Test
    void batchLeaveRecoveryAppliesAtomicallyAndChecksOtherPublishedTimetablesInSameSemester() {
        String runExtFac = "AGT-EXTF-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String runExtRoom = "AGT-EXTR-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String runBatchOk = "AGT-BATC-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();

        Timetable cseTt = null;
        Timetable ecePublishedTt = null;

        try {
            Department cse = departmentRepository.findById(1L).orElseThrow();
            Department ece = departmentRepository.findById(2L).orElseThrow();
            Semester sem1 = semesterRepository.findById(1L).orElseThrow();
            User admin = userRepository.findByEmail("admin@university.edu").orElseThrow();

            // Pick 2 slots not occupied by any pre-existing PUBLISHED timetable in Semester 1
            Set<Long> preExistingBusy = new HashSet<>();
            entrySlotRepository.findPublishedSlotsInSemesterExcluding(1L, null)
                    .forEach(es -> preExistingBusy.add(es.getTimeSlot().getId()));
            List<TimeSlot> freeSlots = timeSlotRepository.findAllByOrderByDayOfWeekAscSlotIndexAsc().stream()
                    .filter(s -> !Boolean.TRUE.equals(s.getIsBreak()))
                    .filter(s -> !preExistingBusy.contains(s.getId()))
                    .filter(s -> !s.getId().equals(36L) && !s.getId().equals(37L))
                    .limit(2)
                    .toList();
            assertEquals(2, freeSlots.size());
            TimeSlot slotA = freeSlots.get(0);
            TimeSlot slotB = freeSlots.get(1);

            Room lh101 = roomRepository.findById(1L).orElseThrow();
            Room lh102 = roomRepository.findById(2L).orElseThrow();
            Faculty fac1 = facultyRepository.findById(1L).orElseThrow(); // CS101 teacher
            Faculty fac2 = facultyRepository.findById(2L).orElseThrow(); // Qualified for CS101 (V3), booked in ECE Published at slotA!
            Faculty fac3 = facultyRepository.findById(3L).orElseThrow(); // Qualified for CS101 (V3), free!
            Faculty fac6 = facultyRepository.findById(6L).orElseThrow(); // Qualified for CS101 (V3), free!
            CourseOffering cseCs101 = offeringRepository.findById(1L).orElseThrow();
            CourseOffering eceEc101 = offeringRepository.findById(9L).orElseThrow();

            // 1. Create CSE timetable with 2 sessions taught by Faculty #1 (slotA and slotB in LH-101)
            cseTt = timetableRepository.save(Timetable.builder()
                    .department(cse).semester(sem1).name("Test CSE Batch TT").status("PENDING_APPROVAL").createdBy(admin).build());

            TimetableEntry cseEntry1 = entryRepository.save(TimetableEntry.builder()
                    .timetable(cseTt).courseOffering(cseCs101).room(lh101).startTimeSlot(slotA).durationSlots(1).entryStatus("SCHEDULED").build());
            entrySlotRepository.save(EntrySlot.builder()
                    .timetableEntry(cseEntry1).timetable(cseTt).timeSlot(slotA).room(lh101).faculty(fac1).section(cseCs101.getSection()).slotOrder(1).build());

            TimetableEntry cseEntry2 = entryRepository.save(TimetableEntry.builder()
                    .timetable(cseTt).courseOffering(cseCs101).room(lh101).startTimeSlot(slotB).durationSlots(1).entryStatus("SCHEDULED").build());
            entrySlotRepository.save(EntrySlot.builder()
                    .timetableEntry(cseEntry2).timetable(cseTt).timeSlot(slotB).room(lh101).faculty(fac1).section(cseCs101.getSection()).slotOrder(1).build());

            // 2. Create another PUBLISHED timetable in the SAME semester (ECE) booking Faculty #2 and Room LH-102 at slotA
            ecePublishedTt = timetableRepository.save(Timetable.builder()
                    .department(ece).semester(sem1).name("Test ECE Published Sem1").status("PUBLISHED").createdBy(admin).build());
            TimetableEntry eceEntry = entryRepository.save(TimetableEntry.builder()
                    .timetable(ecePublishedTt).courseOffering(eceEc101).room(lh102).startTimeSlot(slotA).durationSlots(1).entryStatus("SCHEDULED").build());
            entrySlotRepository.save(EntrySlot.builder()
                    .timetableEntry(eceEntry).timetable(ecePublishedTt).timeSlot(slotA).room(lh102).faculty(fac2).section(eceEc101.getSection()).slotOrder(1).build());

            // Check A: Proposing context includes bookings from other PUBLISHED timetables in the same semester
            final Long ecePublishedId = ecePublishedTt.getId();
            ScheduleEngineRequest engineCtx = timetableService.buildEngineContext(cseTt, 10, true);
            boolean hasEceExternalBooking = engineCtx.getExternalBookings().stream().anyMatch(b ->
                    b.getTimetableId().equals(ecePublishedId)
                            && b.getFacultyId().equals(fac2.getId())
                            && b.getRoomId().equals(lh102.getId())
                            && b.getTimeSlotId().equals(slotA.getId()));
            assertTrue(hasEceExternalBooking, "Engine context must include other PUBLISHED timetable bookings in the same semester");

            // Check B: Approving a substitute (Faculty #2) booked in ECE Published at slotA MUST be rejected as REJECTED_STALE
            auditLogRepository.save(AgentAuditLog.builder()
                    .runId(runExtFac).workflowType("DISRUPTION_RECOVERY").prompt("Substitute fac2")
                    .actorEmail("admin@university.edu").actorRole("ADMIN").timetableId(cseTt.getId()).departmentId(1L)
                    .status("AWAITING_HUMAN_APPROVAL").proposedActionType("APPLY_REALLOCATION")
                    .proposedActionPayload(String.format("""
                            {"timetableId":%d,"departmentId":1,"disruptionType":"FACULTY_LEAVE","replacements":[
                              {"entryId":%d,"strategy":"SUBSTITUTE_FACULTY","substituteFacultyId":%d,"alternateRoomId":%d,
                               "newStartSlotId":%d,"newOccupiedSlotIds":[%d],
                               "expectedFacultyId":%d,"expectedRoomId":%d,"expectedStartSlotId":%d,"expectedOccupiedSlotIds":[%d]}
                            ]}""",
                            cseTt.getId(), cseEntry1.getId(), fac2.getId(), lh101.getId(),
                            slotA.getId(), slotA.getId(), fac1.getId(), lh101.getId(), slotA.getId(), slotA.getId()))
                    .build());

            StaleApprovalException extFacEx = assertThrows(StaleApprovalException.class,
                    () -> agentService.approveRun(runExtFac, "approve conflicting sub", "admin@university.edu"));
            assertTrue(extFacEx.getMessage().contains("EXTERNAL_FACULTY_OVERLAP"));
            assertEquals("REJECTED_STALE", auditLogRepository.findByRunId(runExtFac).orElseThrow().getStatus());

            // Check C: Approving an alternate room (LH-102) booked in ECE Published at slotA MUST be rejected as REJECTED_STALE
            auditLogRepository.save(AgentAuditLog.builder()
                    .runId(runExtRoom).workflowType("DISRUPTION_RECOVERY").prompt("Move to LH-102")
                    .actorEmail("admin@university.edu").actorRole("ADMIN").timetableId(cseTt.getId()).departmentId(1L)
                    .status("AWAITING_HUMAN_APPROVAL").proposedActionType("APPLY_REALLOCATION")
                    .proposedActionPayload(String.format("""
                            {"timetableId":%d,"departmentId":1,"disruptionType":"ROOM_UNAVAILABLE","replacements":[
                              {"entryId":%d,"strategy":"ALTERNATE_ROOM","substituteFacultyId":%d,"alternateRoomId":%d,
                               "newStartSlotId":%d,"newOccupiedSlotIds":[%d],
                               "expectedFacultyId":%d,"expectedRoomId":%d,"expectedStartSlotId":%d,"expectedOccupiedSlotIds":[%d]}
                            ]}""",
                            cseTt.getId(), cseEntry1.getId(), fac1.getId(), lh102.getId(),
                            slotA.getId(), slotA.getId(), fac1.getId(), lh101.getId(), slotA.getId(), slotA.getId()))
                    .build());

            StaleApprovalException extRoomEx = assertThrows(StaleApprovalException.class,
                    () -> agentService.approveRun(runExtRoom, "approve conflicting room", "admin@university.edu"));
            assertTrue(extRoomEx.getMessage().contains("EXTERNAL_ROOM_OVERLAP"));
            assertEquals("REJECTED_STALE", auditLogRepository.findByRunId(runExtRoom).orElseThrow().getStatus());

            // Check D: Approving a valid 2-class batch leave recovery (fac3 for slotA, fac6 for slotB) applies BOTH in one transaction
            auditLogRepository.save(AgentAuditLog.builder()
                    .runId(runBatchOk).workflowType("DISRUPTION_RECOVERY").prompt("Batch replace fac1")
                    .actorEmail("admin@university.edu").actorRole("ADMIN").timetableId(cseTt.getId()).departmentId(1L)
                    .status("AWAITING_HUMAN_APPROVAL").proposedActionType("APPLY_REALLOCATION")
                    .proposedActionPayload(String.format("""
                            {"timetableId":%d,"departmentId":1,"disruptionType":"FACULTY_LEAVE","replacements":[
                              {"entryId":%d,"strategy":"SUBSTITUTE_FACULTY","substituteFacultyId":%d,"alternateRoomId":%d,
                               "newStartSlotId":%d,"newOccupiedSlotIds":[%d],
                               "expectedFacultyId":%d,"expectedRoomId":%d,"expectedStartSlotId":%d,"expectedOccupiedSlotIds":[%d]},
                              {"entryId":%d,"strategy":"SUBSTITUTE_FACULTY","substituteFacultyId":%d,"alternateRoomId":%d,
                               "newStartSlotId":%d,"newOccupiedSlotIds":[%d],
                               "expectedFacultyId":%d,"expectedRoomId":%d,"expectedStartSlotId":%d,"expectedOccupiedSlotIds":[%d]}
                            ]}""",
                            cseTt.getId(),
                            cseEntry1.getId(), fac3.getId(), lh101.getId(), slotA.getId(), slotA.getId(), fac1.getId(), lh101.getId(), slotA.getId(), slotA.getId(),
                            cseEntry2.getId(), fac6.getId(), lh101.getId(), slotB.getId(), slotB.getId(), fac1.getId(), lh101.getId(), slotB.getId(), slotB.getId()))
                    .build());

            Map<String, Object> batchRes = agentService.approveRun(runBatchOk, "Approve batch recovery", "admin@university.edu");
            assertEquals("EXECUTED", batchRes.get("status"));

            List<EntrySlot> updatedEntry1Slots = entrySlotRepository.findByTimetableEntry_Id(cseEntry1.getId());
            List<EntrySlot> updatedEntry2Slots = entrySlotRepository.findByTimetableEntry_Id(cseEntry2.getId());
            assertEquals(fac3.getId(), updatedEntry1Slots.get(0).getFaculty().getId());
            assertEquals(fac6.getId(), updatedEntry2Slots.get(0).getFaculty().getId());
            assertEquals(2, reallocationRepository.findByTimetable_IdOrderByCreatedAtDesc(cseTt.getId()).size());
        } finally {
            if (cseTt != null) timetableRepository.deleteById(cseTt.getId());
            if (ecePublishedTt != null) timetableRepository.deleteById(ecePublishedTt.getId());
            auditLogRepository.findByRunId(runExtFac).ifPresent(auditLogRepository::delete);
            auditLogRepository.findByRunId(runExtRoom).ifPresent(auditLogRepository::delete);
            auditLogRepository.findByRunId(runBatchOk).ifPresent(auditLogRepository::delete);
        }
    }

    @Test
    void reallocationAbortsWhenMovingOneParallelElectiveBreaksSynchronization() {
        Timetable cseSem3Tt = null;
        try {
            Department cse = departmentRepository.findById(1L).orElseThrow();
            Semester sem3 = semesterRepository.findById(2L).orElseThrow();
            User admin = userRepository.findByEmail("admin@university.edu").orElseThrow();

            Room lh101 = roomRepository.findById(1L).orElseThrow();
            Room lh102 = roomRepository.findById(2L).orElseThrow();
            Faculty fac1 = facultyRepository.findById(1L).orElseThrow();
            Faculty fac2 = facultyRepository.findById(2L).orElseThrow();
            CourseOffering el1 = offeringRepository.findById(16L).orElseThrow(); // CS310
            CourseOffering el2 = offeringRepository.findById(17L).orElseThrow(); // CS311
            ElectiveGroup eg = electiveGroupRepository.findById(1L).orElseThrow();

            Set<Long> preExistingBusy = new HashSet<>();
            entrySlotRepository.findPublishedSlotsInSemesterExcluding(2L, null)
                    .forEach(es -> preExistingBusy.add(es.getTimeSlot().getId()));
            Set<Long> facBusyOrUnavail = new HashSet<>();
            availabilityRepository.findByFaculty_Id(fac1.getId()).stream()
                    .filter(a -> Boolean.FALSE.equals(a.getIsAvailable()))
                    .forEach(a -> facBusyOrUnavail.add(a.getTimeSlot().getId()));
            availabilityRepository.findByFaculty_Id(fac2.getId()).stream()
                    .filter(a -> Boolean.FALSE.equals(a.getIsAvailable()))
                    .forEach(a -> facBusyOrUnavail.add(a.getTimeSlot().getId()));

            List<TimeSlot> freeSlots = timeSlotRepository.findAllByOrderByDayOfWeekAscSlotIndexAsc().stream()
                    .filter(s -> !Boolean.TRUE.equals(s.getIsBreak()))
                    .filter(s -> !preExistingBusy.contains(s.getId()))
                    .filter(s -> !facBusyOrUnavail.contains(s.getId()))
                    .limit(2)
                    .toList();
            assertEquals(2, freeSlots.size());
            TimeSlot slotA = freeSlots.get(0);
            TimeSlot slotB = freeSlots.get(1);

            cseSem3Tt = timetableRepository.save(Timetable.builder()
                    .department(cse).semester(sem3).name("Test Parallel Elective Sync TT").status("PENDING_APPROVAL").createdBy(admin).build());

            // Initially both parallel electives occupy slotA synchronously (2 sessions/week in schema; test single session sync move)
            TimetableEntry e1 = entryRepository.save(TimetableEntry.builder()
                    .timetable(cseSem3Tt).courseOffering(el1).room(lh101).startTimeSlot(slotA).durationSlots(1).entryStatus("SCHEDULED").build());
            entrySlotRepository.save(EntrySlot.builder()
                    .timetableEntry(e1).timetable(cseSem3Tt).timeSlot(slotA).room(lh101).faculty(fac1).section(el1.getSection()).electiveGroup(eg).slotOrder(1).build());

            TimetableEntry e2 = entryRepository.save(TimetableEntry.builder()
                    .timetable(cseSem3Tt).courseOffering(el2).room(lh102).startTimeSlot(slotA).durationSlots(1).entryStatus("SCHEDULED").build());
            entrySlotRepository.save(EntrySlot.builder()
                    .timetableEntry(e2).timetable(cseSem3Tt).timeSlot(slotA).room(lh102).faculty(fac2).section(el2.getSection()).electiveGroup(eg).slotOrder(1).build());

            ReallocateApplyRequest unsyncedMove = new ReallocateApplyRequest(
                    e1.getId(), "ROOM_UNAVAILABLE", "RESCHEDULE_SLOT", "Move one elective alone",
                    null, lh101.getId(), slotB.getId(), List.of(slotB.getId()), 1.0
            );
            final Long ttId = cseSem3Tt.getId();
            SchedulingException ex = assertThrows(SchedulingException.class,
                    () -> reallocationService.apply(ttId, unsyncedMove, "admin@university.edu"));
            assertTrue(ex.getDetails() != null && ex.getDetails().toString().contains("ELECTIVE_SYNC_VIOLATION"),
                    () -> "Expected ELECTIVE_SYNC_VIOLATION, got message='" + ex.getMessage() + "', details=" + ex.getDetails());
            // Verify transaction rolled back e1 back to slotA
            assertEquals(slotA.getId(), entryRepository.findById(e1.getId()).orElseThrow().getStartTimeSlot().getId());
        } finally {
            if (cseSem3Tt != null) timetableRepository.deleteById(cseSem3Tt.getId());
        }
    }

    private Map<String, Object> entryMap(
            Long offeringId, Long roomId, Long startSlotId, List<Long> occIds, int duration, Long facId, Long secId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("course_offering_id", offeringId);
        m.put("room_id", roomId);
        m.put("start_time_slot_id", startSlotId);
        m.put("occupied_time_slot_ids", occIds);
        m.put("duration_slots", duration);
        m.put("faculty_id", facId);
        m.put("section_id", secId);
        return m;
    }
}

package com.university.timetable_system.service;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import com.university.timetable_system.dto.SchedulerDtos.*;
import com.university.timetable_system.dto.TimetableDtos.*;
import com.university.timetable_system.entity.*;
import com.university.timetable_system.exception.ResourceNotFoundException;
import com.university.timetable_system.exception.SchedulingException;
import com.university.timetable_system.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestTemplate;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AgentService {

    private final AgentAuditLogRepository auditLogRepository;
    private final TimetableRepository timetableRepository;
    private final TimetableEntryRepository entryRepository;
    private final EntrySlotRepository entrySlotRepository;
    private final DepartmentRepository departmentRepository;
    private final SemesterRepository semesterRepository;
    private final UserRepository userRepository;
    private final TimetableService timetableService;
    private final ReallocationService reallocationService;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    @Value("${app.scheduler.base-url}")
    private String schedulerBaseUrl;

    @SuppressWarnings("unchecked")
    public Map<String, Object> getCapabilities() {
        String url = schedulerBaseUrl + "/api/v1/agent/capabilities";
        try {
            return restTemplate.getForObject(url, Map.class);
        } catch (Exception ex) {
            return Map.of(
                    "framework", "LangGraph StateGraph (Offline)",
                    "error", ex.getMessage()
            );
        }
    }

    @SuppressWarnings("unchecked")
    @Transactional
    public Map<String, Object> execute(Map<String, Object> reqBody, String actorEmail) {
        User actor = userRepository.findByEmail(actorEmail)
                .orElseThrow(() -> new ResourceNotFoundException("Actor not found: " + actorEmail));
        String actorRole = actor.getRole().getName();

        Long timetableId = reqBody.get("timetableId") != null && !reqBody.get("timetableId").toString().isBlank()
                ? Long.valueOf(reqBody.get("timetableId").toString()) : null;
        Long deptId = reqBody.get("departmentId") != null && !reqBody.get("departmentId").toString().isBlank()
                ? Long.valueOf(reqBody.get("departmentId").toString()) : 1L;
        Long semId = reqBody.get("semesterId") != null && !reqBody.get("semesterId").toString().isBlank()
                ? Long.valueOf(reqBody.get("semesterId").toString()) : 2L;

        Timetable contextTt;
        List<ScheduledEntryResult> currentEntries = List.of();

        if (timetableId != null) {
            contextTt = timetableRepository.findById(timetableId)
                    .orElseThrow(() -> new ResourceNotFoundException("Timetable not found: " + timetableId));
            List<TimetableEntry> entries = entryRepository.findByTimetable_Id(timetableId);
            List<EntrySlot> allSlots = entrySlotRepository.findByTimetable_Id(timetableId);
            Map<Long, List<EntrySlot>> byEntry = allSlots.stream()
                    .collect(Collectors.groupingBy(es -> es.getTimetableEntry().getId()));
            currentEntries = entries.stream().map(e -> {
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
        } else {
            Department dept = departmentRepository.findById(deptId)
                    .orElseThrow(() -> new ResourceNotFoundException("Department not found"));
            Semester sem = semesterRepository.findById(semId)
                    .orElseThrow(() -> new ResourceNotFoundException("Semester not found"));
            contextTt = Timetable.builder().department(dept).semester(sem).build();
        }

        ScheduleEngineRequest scheduleContext = timetableService.buildEngineContext(contextTt, 25, true);

        Map<String, Object> enginePayload = new LinkedHashMap<>();
        enginePayload.put("prompt", String.valueOf(reqBody.getOrDefault("prompt", "")));
        enginePayload.put("workflow_hint", reqBody.getOrDefault("workflowHint", "AUTO"));
        enginePayload.put("actor_role", actorRole);
        enginePayload.put("actor_email", actorEmail);
        enginePayload.put("timetable_id", timetableId);
        enginePayload.put("target_faculty_id", reqBody.get("targetFacultyId"));
        enginePayload.put("target_room_id", reqBody.get("targetRoomId"));
        enginePayload.put("target_day_of_week", reqBody.get("targetDayOfWeek"));
        enginePayload.put("schedule_context", scheduleContext);
        enginePayload.put("current_entries", currentEntries);

        String url = schedulerBaseUrl + "/api/v1/agent/execute";
        Map<String, Object> agentRes;
        try {
            agentRes = restTemplate.postForObject(url, enginePayload, Map.class);
        } catch (Exception ex) {
            throw new SchedulingException("Agentic AI service error at " + url + ": " + ex.getMessage(), Map.of("url", url));
        }
        if (agentRes == null) {
            throw new SchedulingException("Empty response from Agentic AI engine", Map.of("url", url));
        }

        Map<String, Object> proposed = (Map<String, Object>) agentRes.get("proposed_action");
        String proposedType = proposed != null ? String.valueOf(proposed.get("action_type")) : null;
        String impactSummary = proposed != null ? String.valueOf(proposed.get("impact_summary")) : null;
        String serializedPayload = null;
        if (proposed != null && proposed.get("payload") != null) {
            try {
                serializedPayload = objectMapper.writeValueAsString(proposed.get("payload"));
            } catch (Exception ignored) { }
        }

        auditLogRepository.save(AgentAuditLog.builder()
                .runId(String.valueOf(agentRes.get("run_id")))
                .workflowType(String.valueOf(agentRes.get("workflow_type")))
                .prompt(String.valueOf(reqBody.getOrDefault("prompt", "")))
                .actorEmail(actorEmail)
                .actorRole(actorRole)
                .timetableId(timetableId)
                .status(String.valueOf(agentRes.get("status")))
                .proposedActionType(proposedType)
                .proposedActionPayload(serializedPayload)
                .impactSummary(impactSummary)
                .finalSummary(String.valueOf(agentRes.getOrDefault("final_summary", "")))
                .totalDurationMs(Double.parseDouble(String.valueOf(agentRes.getOrDefault("total_duration_ms", 0))))
                .build());

        return agentRes;
    }

    @Transactional
    public Map<String, Object> approveRun(String runId, String notes, String actorEmail) {
        AgentAuditLog log = auditLogRepository.findByRunId(runId)
                .orElseThrow(() -> new ResourceNotFoundException("Agent run not found: " + runId));
        if (!"AWAITING_HUMAN_APPROVAL".equals(log.getStatus())) {
            throw new IllegalArgumentException("Agent run " + runId + " is not awaiting approval (status: " + log.getStatus() + ")");
        }

        User actor = userRepository.findByEmail(actorEmail)
                .orElseThrow(() -> new ResourceNotFoundException("Actor not found"));
        String role = actor.getRole().getName();

        Map<String, Object> payload;
        try {
            payload = log.getProposedActionPayload() != null
                    ? objectMapper.readValue(log.getProposedActionPayload(), new TypeReference<>() {})
                    : Map.of();
        } catch (Exception ex) {
            throw new SchedulingException("Failed to deserialize agent proposal payload", Map.of("runId", runId));
        }

        Object executionResult;
        switch (String.valueOf(log.getProposedActionType())) {
            case "APPLY_REALLOCATION" -> {
                Long ttId = Long.valueOf(payload.get("timetableId").toString());
                ReallocateApplyRequest applyReq = new ReallocateApplyRequest();
                applyReq.setEntryId(Long.valueOf(payload.get("entryId").toString()));
                applyReq.setDisruptionType(String.valueOf(payload.get("disruptionType")));
                applyReq.setStrategy(String.valueOf(payload.get("strategy")));
                applyReq.setReason(String.valueOf(payload.getOrDefault("reason", "Approved via AI Agent")));
                if (payload.get("substituteFacultyId") != null)
                    applyReq.setSubstituteFacultyId(Long.valueOf(payload.get("substituteFacultyId").toString()));
                if (payload.get("alternateRoomId") != null)
                    applyReq.setAlternateRoomId(Long.valueOf(payload.get("alternateRoomId").toString()));
                if (payload.get("newStartSlotId") != null)
                    applyReq.setNewStartSlotId(Long.valueOf(payload.get("newStartSlotId").toString()));
                if (payload.get("newOccupiedSlotIds") instanceof List<?> rawIds) {
                    applyReq.setNewOccupiedSlotIds(rawIds.stream().map(o -> Long.valueOf(o.toString())).toList());
                }
                if (payload.get("responseTimeMs") != null)
                    applyReq.setResponseTimeMs(Double.valueOf(payload.get("responseTimeMs").toString()));

                executionResult = reallocationService.apply(ttId, applyReq, actorEmail);
            }
            case "GENERATE_TIMETABLE" -> {
                GenerateRequest genReq = new GenerateRequest();
                genReq.setDepartmentId(Long.valueOf(payload.get("departmentId").toString()));
                genReq.setSemesterId(Long.valueOf(payload.get("semesterId").toString()));
                genReq.setName(String.valueOf(payload.getOrDefault("name", "Agent-Optimized Timetable")));
                genReq.setTimeLimitSeconds(Integer.valueOf(payload.getOrDefault("timeLimitSeconds", 25).toString()));
                executionResult = timetableService.generate(genReq, actorEmail);
            }
            case "PUBLISH_TIMETABLE" -> {
                if (!"ADMIN".equals(role)) {
                    throw new AccessDeniedException("Guardrail enforced: Only ADMIN may approve publishing a timetable.");
                }
                Long ttId = Long.valueOf(payload.get("timetableId").toString());
                executionResult = timetableService.publish(ttId, actorEmail);
            }
            default -> throw new IllegalArgumentException("Unsupported action type: " + log.getProposedActionType());
        }

        log.setStatus("EXECUTED");
        log.setHumanDecision("APPROVED");
        log.setDecidedByEmail(actorEmail);
        log.setDecisionNotes(notes != null ? notes : "Approved via Human-in-the-Loop checkpoint");
        log.setDecidedAt(LocalDateTime.now());
        auditLogRepository.save(log);

        return Map.of(
                "runId", runId,
                "status", "EXECUTED",
                "actionType", log.getProposedActionType(),
                "message", "Human approval recorded. Action executed atomically with zero conflicts.",
                "result", executionResult
        );
    }

    @Transactional
    public AgentAuditLog rejectRun(String runId, String notes, String actorEmail) {
        AgentAuditLog log = auditLogRepository.findByRunId(runId)
                .orElseThrow(() -> new ResourceNotFoundException("Agent run not found: " + runId));
        if (!"AWAITING_HUMAN_APPROVAL".equals(log.getStatus())) {
            throw new IllegalArgumentException("Agent run " + runId + " is not awaiting approval.");
        }
        log.setStatus("REJECTED_BY_HUMAN");
        log.setHumanDecision("REJECTED");
        log.setDecidedByEmail(actorEmail);
        log.setDecisionNotes(notes != null ? notes : "Rejected by human reviewer — no DB changes made");
        log.setDecidedAt(LocalDateTime.now());
        return auditLogRepository.save(log);
    }

    public List<AgentAuditLog> listAuditLogs() {
        return auditLogRepository.findTop30ByOrderByCreatedAtDesc();
    }
}

package com.university.timetable_system.service;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import com.university.timetable_system.dto.SchedulerDtos.*;
import com.university.timetable_system.dto.TimetableDtos.*;
import com.university.timetable_system.entity.*;
import com.university.timetable_system.exception.ResourceNotFoundException;
import com.university.timetable_system.exception.SchedulingException;
import com.university.timetable_system.exception.StaleApprovalException;
import com.university.timetable_system.repository.*;
import com.university.timetable_system.security.DepartmentAccessGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestTemplate;

import java.time.LocalDateTime;
import java.util.*;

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
    private final DepartmentAccessGuard departmentAccessGuard;

    @Value("${app.scheduler.base-url}")
    private String schedulerBaseUrl;

    @Value("${app.agent.approval-ttl-minutes:1440}")
    private long approvalTtlMinutes = 1440L;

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

    /**
     * Executes an agent workflow WITHOUT holding a database transaction open during
     * the external Python engine / LLM HTTP call.
     */
    @SuppressWarnings("unchecked")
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
        List<ScheduledEntryResult> currentEntries;

        if (timetableId != null) {
            contextTt = timetableRepository.findById(timetableId)
                    .orElseThrow(() -> new ResourceNotFoundException("Timetable not found: " + timetableId));
            currentEntries = timetableService.loadCurrentEntriesForEngine(timetableId);
        } else {
            Department dept = departmentRepository.findById(deptId)
                    .orElseThrow(() -> new ResourceNotFoundException("Department not found"));
            Semester sem = semesterRepository.findById(semId)
                    .orElseThrow(() -> new ResourceNotFoundException("Semester not found"));
            contextTt = Timetable.builder().department(dept).semester(sem).build();
            currentEntries = List.of();
        }

        Long targetDeptId = contextTt.getDepartment().getId();
        departmentAccessGuard.assertCanAccessDepartment(actor, targetDeptId);

        // Short read-only transaction loads the exact same faculty set + external published semester bookings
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

        // External HTTP call runs with NO open database transaction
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
        String proposedType = proposed != null && proposed.get("action_type") != null
                ? String.valueOf(proposed.get("action_type")) : null;
        String impactSummary = proposed != null && proposed.get("impact_summary") != null
                ? String.valueOf(proposed.get("impact_summary")) : null;
        String serializedPayload = serializeQuietly(proposed != null ? proposed.get("payload") : null);
        String serializedPreviewEntries = serializeQuietly(proposed != null ? proposed.get("preview_entries") : null);
        String clarificationQuestion = agentRes.get("clarification_question") != null
                ? String.valueOf(agentRes.get("clarification_question")) : null;
        String clarificationOptions = serializeQuietly(agentRes.get("clarification_options"));
        String executionMode = agentRes.get("execution_mode") != null
                ? String.valueOf(agentRes.get("execution_mode")) : "fallback_keyword";

        auditLogRepository.save(AgentAuditLog.builder()
                .runId(String.valueOf(agentRes.get("run_id")))
                .workflowType(String.valueOf(agentRes.get("workflow_type")))
                .prompt(String.valueOf(reqBody.getOrDefault("prompt", "")))
                .actorEmail(actorEmail)
                .actorRole(actorRole)
                .timetableId(timetableId)
                .departmentId(targetDeptId)
                .executionMode(executionMode)
                .status(String.valueOf(agentRes.get("status")))
                .clarificationQuestion(clarificationQuestion)
                .clarificationOptions(clarificationOptions)
                .proposedActionType(proposedType)
                .proposedActionPayload(serializedPayload)
                .proposedEntriesJson(serializedPreviewEntries)
                .impactSummary(impactSummary)
                .finalSummary(String.valueOf(agentRes.getOrDefault("final_summary", "")))
                .totalDurationMs(Double.parseDouble(String.valueOf(agentRes.getOrDefault("total_duration_ms", 0))))
                .build());

        return agentRes;
    }

    /**
     * Approves and executes the EXACT previewed action after re-validating against
     * current live database state (including other published timetables in the same semester).
     * Never re-runs the solver. If the preview is now stale or invalid, marks the run
     * REJECTED_STALE, commits zero timetable changes, and throws StaleApprovalException (409).
     */
    @SuppressWarnings("unchecked")
    @Transactional(noRollbackFor = StaleApprovalException.class)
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

        departmentAccessGuard.assertCanAccessDepartment(actor, resolveRunDepartmentId(log, payload));

        if (approvalTtlMinutes > 0 && log.getCreatedAt() != null
                && log.getCreatedAt().plusMinutes(approvalTtlMinutes).isBefore(LocalDateTime.now())) {
            String expiredMsg = "Agent approval request expired after " + approvalTtlMinutes
                    + " minutes; re-run the workflow against current live data.";
            throw rejectAsStale(log, actorEmail, expiredMsg, List.of(expiredMsg));
        }

        Object executionResult;
        switch (String.valueOf(log.getProposedActionType())) {
            case "APPLY_REALLOCATION" -> {
                Long ttId = Long.valueOf(payload.get("timetableId").toString());
                List<Map<String, Object>> replacements = extractReplacementsList(payload);

                // Re-validate ALL proposed replacements against current live DB + other published timetables BEFORE writing
                List<String> staleReasons = reallocationService.validateBatchForApproval(ttId, replacements);
                if (!staleReasons.isEmpty()) {
                    throw rejectAsStale(log, actorEmail,
                            "Proposed leave/room recovery is stale or now conflicts with current data: "
                                    + String.join("; ", staleReasons),
                            staleReasons);
                }

                List<ReallocateApplyRequest> batchRequests = replacements.stream()
                        .map(rep -> toApplyRequest(rep, payload))
                        .toList();
                executionResult = reallocationService.applyBatch(ttId, batchRequests, actorEmail);
            }
            case "GENERATE_TIMETABLE" -> {
                Long deptId = Long.valueOf(payload.get("departmentId").toString());
                Long semId = Long.valueOf(payload.get("semesterId").toString());
                String name = String.valueOf(payload.getOrDefault("name", "Agent-Optimized Timetable"));

                List<ScheduledEntryResult> previewEntries = deserializePreviewEntries(log.getProposedEntriesJson());
                try {
                    executionResult = timetableService.validateAndPersistPreviewedTimetable(
                            deptId, semId, name, payload, previewEntries, actor);
                } catch (StaleApprovalException ex) {
                    List<String> reasons = ex.getDetails() != null && ex.getDetails().get("reasons") instanceof List<?> raw
                            ? raw.stream().map(Object::toString).toList()
                            : List.of(ex.getMessage());
                    throw rejectAsStale(log, actorEmail, ex.getMessage(), reasons);
                }
            }
            case "PUBLISH_TIMETABLE" -> {
                if (!"ADMIN".equals(role)) {
                    throw new AccessDeniedException("Guardrail enforced: Only ADMIN may approve publishing a timetable.");
                }
                Long ttId = Long.valueOf(payload.get("timetableId").toString());
                List<ConflictDetail> liveConflicts = timetableService.getConflicts(ttId);
                if (!liveConflicts.isEmpty()) {
                    List<String> reasons = liveConflicts.stream()
                            .map(c -> "[" + c.getConflictType() + "] " + c.getMessage())
                            .toList();
                    throw rejectAsStale(log, actorEmail,
                            "Cannot publish timetable #" + ttId + ": live validation detected "
                                    + liveConflicts.size() + " conflict(s): " + String.join("; ", reasons),
                            reasons);
                }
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
                "message", "Human approval recorded. Exact previewed changes were re-validated and applied atomically with zero conflicts.",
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
        User actor = userRepository.findByEmail(actorEmail)
                .orElseThrow(() -> new ResourceNotFoundException("Actor not found"));
        Map<String, Object> payload = Map.of();
        if (log.getProposedActionPayload() != null) {
            try {
                payload = objectMapper.readValue(log.getProposedActionPayload(), new TypeReference<>() {});
            } catch (Exception ignored) { }
        }
        departmentAccessGuard.assertCanAccessDepartment(actor, resolveRunDepartmentId(log, payload));

        log.setStatus("REJECTED_BY_HUMAN");
        log.setHumanDecision("REJECTED");
        log.setDecidedByEmail(actorEmail);
        log.setDecisionNotes(notes != null ? notes : "Rejected by human reviewer — no DB changes made");
        log.setDecidedAt(LocalDateTime.now());
        return auditLogRepository.save(log);
    }

    private StaleApprovalException rejectAsStale(
            AgentAuditLog log, String actorEmail, String message, List<String> reasons) {
        log.setStatus("REJECTED_STALE");
        log.setHumanDecision("REJECTED_STALE");
        log.setDecidedByEmail(actorEmail);
        log.setDecisionNotes(message);
        log.setDecidedAt(LocalDateTime.now());
        auditLogRepository.save(log);
        return new StaleApprovalException(message, Map.of(
                "runId", log.getRunId(),
                "status", "REJECTED_STALE",
                "reasons", reasons
        ));
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> extractReplacementsList(Map<String, Object> payload) {
        if (payload.get("replacements") instanceof List<?> rawList && !rawList.isEmpty()) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Object item : rawList) {
                if (item instanceof Map<?, ?> m) {
                    out.add((Map<String, Object>) m);
                }
            }
            return out;
        }
        // Backward compatibility for single-entry V5 payloads
        if (payload.get("entryId") != null) {
            return List.of(payload);
        }
        return List.of();
    }

    private ReallocateApplyRequest toApplyRequest(Map<String, Object> rep, Map<String, Object> rootPayload) {
        ReallocateApplyRequest applyReq = new ReallocateApplyRequest();
        applyReq.setEntryId(Long.valueOf(rep.get("entryId").toString()));
        applyReq.setDisruptionType(String.valueOf(rep.getOrDefault("disruptionType",
                rootPayload.getOrDefault("disruptionType", "FACULTY_LEAVE"))));
        applyReq.setStrategy(String.valueOf(rep.get("strategy")));
        applyReq.setReason(String.valueOf(rep.getOrDefault("reason",
                rootPayload.getOrDefault("reason", "Approved via AI Agent"))));
        if (rep.get("substituteFacultyId") != null) {
            applyReq.setSubstituteFacultyId(Long.valueOf(rep.get("substituteFacultyId").toString()));
        }
        if (rep.get("alternateRoomId") != null) {
            applyReq.setAlternateRoomId(Long.valueOf(rep.get("alternateRoomId").toString()));
        }
        if (rep.get("newStartSlotId") != null) {
            applyReq.setNewStartSlotId(Long.valueOf(rep.get("newStartSlotId").toString()));
        }
        if (rep.get("newOccupiedSlotIds") instanceof List<?> rawIds) {
            applyReq.setNewOccupiedSlotIds(rawIds.stream().map(o -> Long.valueOf(o.toString())).toList());
        }
        Object rt = rep.get("responseTimeMs") != null ? rep.get("responseTimeMs") : rootPayload.get("responseTimeMs");
        if (rt != null) {
            applyReq.setResponseTimeMs(Double.valueOf(rt.toString()));
        }
        return applyReq;
    }

    private List<ScheduledEntryResult> deserializePreviewEntries(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<ScheduledEntryResult>>() {});
        } catch (Exception ex) {
            return List.of();
        }
    }

    private String serializeQuietly(Object obj) {
        if (obj == null) return null;
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ignored) {
            return null;
        }
    }

    private Long resolveRunDepartmentId(AgentAuditLog log, Map<String, Object> payload) {
        if (log.getDepartmentId() != null) {
            return log.getDepartmentId();
        }
        if (payload != null && payload.get("departmentId") != null) {
            return Long.valueOf(payload.get("departmentId").toString());
        }
        Long ttId = log.getTimetableId();
        if (ttId == null && payload != null && payload.get("timetableId") != null) {
            ttId = Long.valueOf(payload.get("timetableId").toString());
        }
        if (ttId != null) {
            return timetableRepository.findById(ttId)
                    .map(t -> t.getDepartment() != null ? t.getDepartment().getId() : null)
                    .orElse(null);
        }
        return null;
    }

    public List<AgentAuditLog> listAuditLogs() {
        return auditLogRepository.findTop30ByOrderByCreatedAtDesc();
    }
}

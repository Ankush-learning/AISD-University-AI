package com.university.timetable_system.controller;

import com.university.timetable_system.entity.AgentAuditLog;
import com.university.timetable_system.service.AgentService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/agent")
@RequiredArgsConstructor
public class AgentController {

    private final AgentService agentService;

    @GetMapping("/capabilities")
    public Map<String, Object> capabilities() {
        return agentService.getCapabilities();
    }

    @PostMapping("/execute")
    @PreAuthorize("hasAnyRole('ADMIN', 'HOD')")
    public Map<String, Object> execute(@RequestBody Map<String, Object> body, Authentication auth) {
        return agentService.execute(body, auth.getName());
    }

    @PostMapping("/runs/{runId}/approve")
    @PreAuthorize("hasAnyRole('ADMIN', 'HOD')")
    public Map<String, Object> approve(
            @PathVariable String runId,
            @RequestBody(required = false) Map<String, String> body,
            Authentication auth) {
        String notes = body != null ? body.get("notes") : null;
        return agentService.approveRun(runId, notes, auth.getName());
    }

    @PostMapping("/runs/{runId}/reject")
    @PreAuthorize("hasAnyRole('ADMIN', 'HOD')")
    public AgentAuditLog reject(
            @PathVariable String runId,
            @RequestBody(required = false) Map<String, String> body,
            Authentication auth) {
        String notes = body != null ? body.get("notes") : null;
        return agentService.rejectRun(runId, notes, auth.getName());
    }

    @GetMapping("/audit-logs")
    @PreAuthorize("hasAnyRole('ADMIN', 'HOD')")
    public List<AgentAuditLog> auditLogs() {
        return agentService.listAuditLogs();
    }
}

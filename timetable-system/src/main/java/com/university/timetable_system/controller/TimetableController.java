package com.university.timetable_system.controller;

import com.university.timetable_system.dto.SchedulerDtos.ConflictDetail;
import com.university.timetable_system.dto.TimetableDtos.*;
import com.university.timetable_system.entity.Timetable;
import com.university.timetable_system.service.TimetableService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/timetables")
@RequiredArgsConstructor
public class TimetableController {

    private final TimetableService timetableService;

    @GetMapping
    public List<Timetable> listAll() {
        return timetableService.listAll();
    }

    @PostMapping("/generate")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('ADMIN', 'HOD')")
    public TimetableDetailResponse generate(@Valid @RequestBody GenerateRequest request, Authentication auth) {
        return timetableService.generate(request, auth.getName());
    }

    @GetMapping("/{id}")
    public TimetableDetailResponse getById(@PathVariable Long id) {
        return timetableService.getDetail(id);
    }

    @GetMapping("/{id}/conflicts")
    public List<ConflictDetail> getConflicts(@PathVariable Long id) {
        return timetableService.getConflicts(id);
    }

    @GetMapping("/{id}/statistics")
    public StatisticsResponse getStatistics(@PathVariable Long id) {
        return timetableService.getStatistics(id);
    }

    @PostMapping("/{id}/review")
    @PreAuthorize("hasAnyRole('HOD', 'ADMIN')")
    public Timetable review(@PathVariable Long id, @Valid @RequestBody ReviewRequest request, Authentication auth) {
        return timetableService.review(id, request, auth.getName());
    }

    @PostMapping("/{id}/publish")
    @PreAuthorize("hasRole('ADMIN')")
    public Timetable publish(@PathVariable Long id, Authentication auth) {
        return timetableService.publish(id, auth.getName());
    }

    @PostMapping("/{id}/regenerate")
    @PreAuthorize("hasAnyRole('ADMIN', 'HOD')")
    public TimetableDetailResponse regenerate(
            @PathVariable Long id,
            @RequestBody(required = false) Map<String, Integer> body,
            Authentication auth) {
        Integer limit = body != null ? body.get("timeLimitSeconds") : 30;
        return timetableService.regenerate(id, limit, auth.getName());
    }

    @PostMapping("/report-conflict")
    @PreAuthorize("hasAnyRole('FACULTY', 'HOD', 'ADMIN')")
    public Map<String, String> reportConflict(@RequestBody ConflictReportRequest request, Authentication auth) {
        timetableService.reportConflict(request, auth.getName());
        return Map.of("status", "Conflict report submitted to administration");
    }
}

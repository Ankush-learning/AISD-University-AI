package com.university.timetable_system.controller;

import com.university.timetable_system.dto.TimetableDtos.*;
import com.university.timetable_system.entity.*;
import com.university.timetable_system.exception.ResourceNotFoundException;
import com.university.timetable_system.repository.*;
import com.university.timetable_system.service.ReallocationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class ReallocationController {

    private final ReallocationService reallocationService;
    private final ElectiveGroupRepository electiveGroupRepository;
    private final DepartmentRepository departmentRepository;
    private final SemesterRepository semesterRepository;
    private final SectionRepository sectionRepository;
    private final CourseOfferingRepository offeringRepository;

    // --- Dynamic Reallocation (< 10s SLA) ---
    @PostMapping("/timetables/{id}/reallocate/recommend")
    @PreAuthorize("hasAnyRole('ADMIN', 'HOD')")
    public Map<String, Object> recommend(
            @PathVariable Long id,
            @Valid @RequestBody ReallocateTriggerRequest req,
            Authentication auth) {
        return reallocationService.recommend(id, req, auth.getName());
    }

    @PostMapping("/timetables/{id}/reallocate/apply")
    @PreAuthorize("hasAnyRole('ADMIN', 'HOD')")
    public ReallocationRequestEntity apply(
            @PathVariable Long id,
            @Valid @RequestBody ReallocateApplyRequest req,
            Authentication auth) {
        return reallocationService.apply(id, req, auth.getName());
    }

    @GetMapping("/timetables/{id}/reallocations")
    public List<ReallocationRequestEntity> history(@PathVariable Long id) {
        return reallocationService.history(id);
    }

    // --- Multi-Department Benchmark Suite (60 courses, 32 rooms) ---
    @GetMapping("/timetables/benchmark")
    @PreAuthorize("hasAnyRole('ADMIN', 'HOD')")
    public Map<String, Object> runBenchmark() {
        return reallocationService.runBenchmark();
    }

    // --- Elective Groups CRUD ---
    @GetMapping("/elective-groups")
    public List<ElectiveGroup> listElectiveGroups() {
        return electiveGroupRepository.findAll();
    }

    @PostMapping("/elective-groups")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public ElectiveGroup createElectiveGroup(@RequestBody Map<String, Object> body) {
        Department dept = departmentRepository.findById(Long.valueOf(body.get("departmentId").toString()))
                .orElseThrow(() -> new ResourceNotFoundException("Department not found"));
        Semester sem = semesterRepository.findById(Long.valueOf(body.get("semesterId").toString()))
                .orElseThrow(() -> new ResourceNotFoundException("Semester not found"));
        Section sec = sectionRepository.findById(Long.valueOf(body.get("sectionId").toString()))
                .orElseThrow(() -> new ResourceNotFoundException("Section not found"));

        Set<CourseOffering> offs = new HashSet<>();
        if (body.get("offeringIds") instanceof List<?> ids) {
            for (Object o : ids) {
                offeringRepository.findById(Long.valueOf(o.toString())).ifPresent(offs::add);
            }
        }
        return electiveGroupRepository.save(ElectiveGroup.builder()
                .department(dept)
                .semester(sem)
                .section(sec)
                .code(body.get("code").toString())
                .name(body.get("name").toString())
                .mustBeParallel(Boolean.valueOf(body.getOrDefault("mustBeParallel", true).toString()))
                .description(body.get("description") != null ? body.get("description").toString() : null)
                .offerings(offs)
                .build());
    }
}

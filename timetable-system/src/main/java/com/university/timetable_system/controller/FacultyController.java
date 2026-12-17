package com.university.timetable_system.controller;

import com.university.timetable_system.entity.*;
import com.university.timetable_system.exception.ResourceNotFoundException;
import com.university.timetable_system.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/faculty")
@RequiredArgsConstructor
public class FacultyController {

    private final FacultyRepository facultyRepository;
    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final DepartmentRepository departmentRepository;
    private final TimeSlotRepository timeSlotRepository;
    private final FacultyAvailabilityRepository availabilityRepository;
    private final FacultyPreferenceRepository preferenceRepository;
    private final PasswordEncoder passwordEncoder;

    @GetMapping
    public List<Faculty> listAll() {
        return facultyRepository.findAll();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public Faculty createFaculty(@RequestBody Map<String, Object> body) {
        Department dept = departmentRepository.findById(Long.valueOf(body.get("departmentId").toString()))
                .orElseThrow(() -> new ResourceNotFoundException("Department not found"));
        Role role = roleRepository.findByName("FACULTY")
                .orElseThrow(() -> new ResourceNotFoundException("FACULTY role missing"));

        User user = userRepository.save(User.builder()
                .email(body.get("email").toString())
                .fullName(body.get("fullName").toString())
                .passwordHash(passwordEncoder.encode(body.getOrDefault("password", "password123").toString()))
                .role(role)
                .department(dept)
                .isActive(true)
                .build());

        return facultyRepository.save(Faculty.builder()
                .user(user)
                .department(dept)
                .employeeCode(body.get("employeeCode").toString())
                .designation(body.getOrDefault("designation", "Assistant Professor").toString())
                .maxWeeklyHours(Integer.valueOf(body.getOrDefault("maxWeeklyHours", 18).toString()))
                .maxConsecutiveHours(Integer.valueOf(body.getOrDefault("maxConsecutiveHours", 3).toString()))
                .build());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('ADMIN')")
    public void deleteFaculty(@PathVariable Long id) {
        facultyRepository.deleteById(id);
    }

    @GetMapping("/{id}/availability")
    public List<FacultyAvailability> getAvailability(@PathVariable Long id) {
        return availabilityRepository.findByFaculty_Id(id);
    }

    @PutMapping("/{id}/availability")
    @PreAuthorize("hasAnyRole('ADMIN', 'FACULTY')")
    @Transactional
    public List<FacultyAvailability> updateAvailability(
            @PathVariable Long id,
            @RequestBody List<Map<String, Object>> items,
            Authentication auth) {
        Faculty fac = facultyRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Faculty not found"));
        assertAdminOrOwner(fac, auth);

        availabilityRepository.deleteByFaculty_Id(id);
        availabilityRepository.flush();

        List<FacultyAvailability> saved = new ArrayList<>();
        for (Map<String, Object> item : items) {
            TimeSlot slot = timeSlotRepository.findById(Long.valueOf(item.get("timeSlotId").toString()))
                    .orElseThrow(() -> new ResourceNotFoundException("TimeSlot not found"));
            saved.add(availabilityRepository.save(FacultyAvailability.builder()
                    .faculty(fac)
                    .timeSlot(slot)
                    .isAvailable(Boolean.valueOf(item.getOrDefault("isAvailable", true).toString()))
                    .reason(item.get("reason") != null ? item.get("reason").toString() : null)
                    .build()));
        }
        return saved;
    }

    @GetMapping("/{id}/preferences")
    public List<FacultyPreference> getPreferences(@PathVariable Long id) {
        return preferenceRepository.findByFaculty_Id(id);
    }

    @PutMapping("/{id}/preferences")
    @PreAuthorize("hasAnyRole('ADMIN', 'FACULTY')")
    @Transactional
    public List<FacultyPreference> updatePreferences(
            @PathVariable Long id,
            @RequestBody List<Map<String, Object>> items,
            Authentication auth) {
        Faculty fac = facultyRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Faculty not found"));
        assertAdminOrOwner(fac, auth);

        preferenceRepository.deleteByFaculty_Id(id);
        preferenceRepository.flush();

        List<FacultyPreference> saved = new ArrayList<>();
        for (Map<String, Object> item : items) {
            TimeSlot slot = timeSlotRepository.findById(Long.valueOf(item.get("timeSlotId").toString()))
                    .orElseThrow(() -> new ResourceNotFoundException("TimeSlot not found"));
            saved.add(preferenceRepository.save(FacultyPreference.builder()
                    .faculty(fac)
                    .timeSlot(slot)
                    .preferenceLevel(item.getOrDefault("preferenceLevel", "PREFERRED").toString())
                    .weight(Integer.valueOf(item.getOrDefault("weight", 10).toString()))
                    .build()));
        }
        return saved;
    }

    private void assertAdminOrOwner(Faculty fac, Authentication auth) {
        if (auth == null) {
            throw new AccessDeniedException("Authentication is required.");
        }
        boolean isAdmin = auth.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
        if (isAdmin) {
            return;
        }
        String ownerEmail = fac.getUser() != null ? fac.getUser().getEmail() : null;
        if (ownerEmail == null || !ownerEmail.equalsIgnoreCase(auth.getName())) {
            throw new AccessDeniedException("Only the faculty member or an ADMIN may edit availability or preferences.");
        }
    }
}

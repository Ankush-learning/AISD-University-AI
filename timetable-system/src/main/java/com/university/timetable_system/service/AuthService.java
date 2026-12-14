package com.university.timetable_system.service;

import com.university.timetable_system.dto.AuthDtos.*;
import com.university.timetable_system.entity.*;
import com.university.timetable_system.exception.ResourceNotFoundException;
import com.university.timetable_system.repository.*;
import com.university.timetable_system.security.JwtService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final DepartmentRepository departmentRepository;
    private final SectionRepository sectionRepository;
    private final FacultyRepository facultyRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final AuthenticationManager authenticationManager;

    @Transactional
    public AuthResponse register(RegisterRequest req) {
        if (userRepository.existsByEmail(req.getEmail())) {
            throw new IllegalArgumentException("Email is already registered: " + req.getEmail());
        }
        Role role = roleRepository.findByName(req.getRole().toUpperCase())
                .orElseThrow(() -> new ResourceNotFoundException("Invalid role: " + req.getRole()));

        Department dept = req.getDepartmentId() != null
                ? departmentRepository.findById(req.getDepartmentId()).orElse(null)
                : null;
        Section section = req.getSectionId() != null
                ? sectionRepository.findById(req.getSectionId()).orElse(null)
                : null;

        User user = userRepository.save(User.builder()
                .email(req.getEmail())
                .passwordHash(passwordEncoder.encode(req.getPassword()))
                .fullName(req.getFullName())
                .role(role)
                .department(dept)
                .section(section)
                .isActive(true)
                .build());

        Long facultyId = null;
        if ("FACULTY".equals(role.getName()) && dept != null) {
            Faculty fac = facultyRepository.save(Faculty.builder()
                    .user(user)
                    .department(dept)
                    .employeeCode("FAC-" + user.getId())
                    .designation("Assistant Professor")
                    .maxWeeklyHours(18)
                    .maxConsecutiveHours(3)
                    .build());
            facultyId = fac.getId();
        }

        String token = jwtService.generateToken(user.getEmail(), role.getName(), user.getId());
        return AuthResponse.builder()
                .token(token)
                .userId(user.getId())
                .email(user.getEmail())
                .fullName(user.getFullName())
                .role(role.getName())
                .departmentId(dept != null ? dept.getId() : null)
                .sectionId(section != null ? section.getId() : null)
                .facultyId(facultyId)
                .build();
    }

    public AuthResponse login(LoginRequest req) {
        authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(req.getEmail(), req.getPassword()));
        User user = userRepository.findByEmail(req.getEmail())
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        Long facultyId = facultyRepository.findByUser_Id(user.getId()).map(Faculty::getId).orElse(null);
        String token = jwtService.generateToken(user.getEmail(), user.getRole().getName(), user.getId());
        return AuthResponse.builder()
                .token(token)
                .userId(user.getId())
                .email(user.getEmail())
                .fullName(user.getFullName())
                .role(user.getRole().getName())
                .departmentId(user.getDepartment() != null ? user.getDepartment().getId() : null)
                .sectionId(user.getSection() != null ? user.getSection().getId() : null)
                .facultyId(facultyId)
                .build();
    }
}

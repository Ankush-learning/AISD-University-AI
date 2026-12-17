package com.university.timetable_system.security;

import com.university.timetable_system.entity.User;
import com.university.timetable_system.exception.ResourceNotFoundException;
import com.university.timetable_system.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

/**
 * Shared authorization guard enforcing that HOD users may only perform
 * scheduling, review, reallocation, and agent actions within their own department.
 */
@Component
@RequiredArgsConstructor
public class DepartmentAccessGuard {

    private final UserRepository userRepository;

    public void assertCanAccessDepartment(String actorEmail, Long targetDepartmentId) {
        if (actorEmail == null || actorEmail.isBlank()) {
            throw new AccessDeniedException("Authentication is required.");
        }
        User actor = userRepository.findByEmail(actorEmail)
                .orElseThrow(() -> new ResourceNotFoundException("Actor not found: " + actorEmail));
        assertCanAccessDepartment(actor, targetDepartmentId);
    }

    public void assertCanAccessDepartment(User actor, Long targetDepartmentId) {
        if (actor == null || actor.getRole() == null) {
            throw new AccessDeniedException("Authenticated user role is required.");
        }
        if ("HOD".equalsIgnoreCase(actor.getRole().getName())) {
            Long hodDeptId = actor.getDepartment() != null ? actor.getDepartment().getId() : null;
            if (hodDeptId == null || targetDepartmentId == null || !hodDeptId.equals(targetDepartmentId)) {
                throw new AccessDeniedException(
                        "HOD users may only manage schedules, reallocations, and agent runs for their own department.");
            }
        }
    }
}

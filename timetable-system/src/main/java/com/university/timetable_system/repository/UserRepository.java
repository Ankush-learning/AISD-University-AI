package com.university.timetable_system.repository;

import com.university.timetable_system.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByEmail(String email);
    boolean existsByEmail(String email);
    List<User> findByRole_Name(String roleName);
    List<User> findByDepartment_IdAndRole_Name(Long departmentId, String roleName);
}

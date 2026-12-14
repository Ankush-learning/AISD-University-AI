package com.university.timetable_system.entity;

import jakarta.persistence.*;
import lombok.*;

@Entity
@Table(name = "scheduling_constraints")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class SchedulingConstraint {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "department_id")
    private Department department;

    @Column(name = "constraint_code", nullable = false, length = 60)
    private String constraintCode;

    @Column(nullable = false, length = 120)
    private String name;

    @Column(name = "constraint_type", nullable = false, length = 10)
    private String constraintType;

    @Column(nullable = false)
    @Builder.Default
    private Integer weight = 10;

    @Column(name = "is_enabled", nullable = false)
    @Builder.Default
    private Boolean isEnabled = true;

    @Column(columnDefinition = "TEXT")
    private String description;
}

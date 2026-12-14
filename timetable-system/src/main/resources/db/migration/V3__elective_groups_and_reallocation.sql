-- ============================================================================
-- V3__elective_groups_and_reallocation.sql
-- Adds Elective Groups, Cross-Department Faculty Qualifications,
-- Dynamic Reallocation Audit Log, and Preference Satisfaction Metrics
-- ============================================================================

-- 1. Elective Groups (maps student elective baskets/combinations)
CREATE TABLE elective_groups (
    id BIGSERIAL PRIMARY KEY,
    department_id BIGINT NOT NULL REFERENCES departments(id) ON DELETE RESTRICT,
    semester_id BIGINT NOT NULL REFERENCES semesters(id) ON DELETE RESTRICT,
    section_id BIGINT NOT NULL REFERENCES sections(id) ON DELETE RESTRICT,
    code VARCHAR(30) NOT NULL UNIQUE,
    name VARCHAR(120) NOT NULL,
    must_be_parallel BOOLEAN NOT NULL DEFAULT TRUE,
    description TEXT
);

-- 2. Elective Group Offerings (M:N linking elective baskets to course offerings)
CREATE TABLE elective_group_offerings (
    elective_group_id BIGINT NOT NULL REFERENCES elective_groups(id) ON DELETE CASCADE,
    course_offering_id BIGINT NOT NULL REFERENCES course_offerings(id) ON DELETE CASCADE,
    PRIMARY KEY (elective_group_id, course_offering_id)
);

-- 3. Faculty Course Qualifications (supports cross-department substitute matching)
CREATE TABLE faculty_course_qualifications (
    faculty_id BIGINT NOT NULL REFERENCES faculty(id) ON DELETE CASCADE,
    course_id BIGINT NOT NULL REFERENCES courses(id) ON DELETE CASCADE,
    proficiency_level INT NOT NULL DEFAULT 3,
    CONSTRAINT chk_proficiency CHECK (proficiency_level BETWEEN 1 AND 5),
    PRIMARY KEY (faculty_id, course_id)
);

-- 4. Dynamic Reallocation Audit Log
CREATE TABLE reallocation_requests (
    id BIGSERIAL PRIMARY KEY,
    timetable_id BIGINT NOT NULL REFERENCES timetables(id) ON DELETE CASCADE,
    timetable_entry_id BIGINT REFERENCES timetable_entries(id) ON DELETE SET NULL,
    disruption_type VARCHAR(30) NOT NULL,
    reason TEXT,
    original_faculty_id BIGINT REFERENCES faculty(id) ON DELETE SET NULL,
    substitute_faculty_id BIGINT REFERENCES faculty(id) ON DELETE SET NULL,
    original_room_id BIGINT REFERENCES rooms(id) ON DELETE SET NULL,
    alternate_room_id BIGINT REFERENCES rooms(id) ON DELETE SET NULL,
    original_start_slot_id BIGINT REFERENCES time_slots(id) ON DELETE SET NULL,
    new_start_slot_id BIGINT REFERENCES time_slots(id) ON DELETE SET NULL,
    strategy_applied VARCHAR(40) NOT NULL,
    response_time_ms DOUBLE PRECISION NOT NULL DEFAULT 0,
    status VARCHAR(20) NOT NULL DEFAULT 'APPLIED',
    requested_by BIGINT REFERENCES users(id) ON DELETE SET NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_disruption_type CHECK (disruption_type IN ('FACULTY_LEAVE', 'ROOM_UNAVAILABLE', 'SPECIAL_EVENT')),
    CONSTRAINT chk_realloc_status CHECK (status IN ('RECOMMENDED', 'APPLIED', 'REJECTED'))
);

-- 5. Add AI Optimization Metrics to Timetables
ALTER TABLE timetables
    ADD COLUMN faculty_preference_satisfaction_pct DOUBLE PRECISION,
    ADD COLUMN active_room_utilization_pct DOUBLE PRECISION;

-- 6. Support Parallel Elective Groups cleanly in entry_slots while keeping zero-conflict DB integrity
ALTER TABLE entry_slots
    ADD COLUMN elective_group_id BIGINT REFERENCES elective_groups(id) ON DELETE SET NULL;

ALTER TABLE entry_slots
    DROP CONSTRAINT uq_entry_slots_section;

-- Non-elective (core) classes can never overlap for the same section at the same slot
CREATE UNIQUE INDEX uq_entry_slots_section_core
    ON entry_slots (timetable_id, section_id, time_slot_id)
    WHERE elective_group_id IS NULL;

CREATE INDEX idx_elective_groups_dept_sem ON elective_groups(department_id, semester_id);
CREATE INDEX idx_realloc_timetable ON reallocation_requests(timetable_id, created_at DESC);

-- ============================================================================
-- Seed Elective Courses, Elective Group, & Cross-Department Faculty Qualifications
-- ============================================================================

INSERT INTO courses (id, department_id, code, title, credits, difficulty_level, is_elective) VALUES
(11, 1, 'CS310', 'Applied Machine Learning (Elective)', 3, 4, TRUE),
(12, 1, 'CS311', 'Cloud & Cybersecurity (Elective)',    3, 4, TRUE);

INSERT INTO course_offerings (id, course_id, section_id, faculty_id, sessions_per_week, duration_slots, session_type, required_room_type) VALUES
(16, 11, 2, 1, 2, 1, 'LECTURE', 'CLASSROOM'),
(17, 12, 2, 2, 2, 1, 'LECTURE', 'CLASSROOM');

INSERT INTO elective_groups (id, department_id, semester_id, section_id, code, name, must_be_parallel, description) VALUES
(1, 1, 2, 2, 'CSE-SEM3-EL1', 'CSE Semester 3 Technical Elective Basket A', TRUE,
 'Students choose between Applied Machine Learning and Cloud & Cybersecurity; both run in parallel slots.');

INSERT INTO elective_group_offerings (elective_group_id, course_offering_id) VALUES
(1, 16),
(1, 17);

-- Cross-department and within-department faculty qualifications for smart substitute recommendations
INSERT INTO faculty_course_qualifications (faculty_id, course_id, proficiency_level) VALUES
(1, 1, 5), (1, 3, 4), (1, 11, 5),
(2, 2, 5), (2, 12, 5), (2, 1, 4),
(3, 1, 5), (3, 3, 4), (3, 4, 4),
(4, 3, 5), (4, 5, 4), (4, 11, 4),
(5, 4, 5), (5, 3, 4), (5, 12, 4),
(6, 5, 5), (6, 4, 4), (6, 1, 3),
(7, 6, 5), (7, 7, 4), (7, 9, 4),
(8, 7, 5), (8, 6, 4), (8, 10, 4),
(9, 8, 5), (9, 10, 4), (9, 11, 4),  -- Cross-dept AI/DSP qualification
(10, 9, 5), (10, 6, 4), (10, 1, 4), -- Cross-dept programming qualification
(11, 9, 5), (11, 8, 4),
(12, 10, 5), (12, 7, 4);

SELECT setval('courses_id_seq', (SELECT MAX(id) FROM courses));
SELECT setval('course_offerings_id_seq', (SELECT MAX(id) FROM course_offerings));
SELECT setval('elective_groups_id_seq', (SELECT MAX(id) FROM elective_groups));

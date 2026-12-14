-- ============================================================================
-- V1__init_schema.sql
-- Intelligent University Timetable and Resource Scheduling System (3NF Schema)
-- ============================================================================

-- 1. Roles
CREATE TABLE roles (
    id BIGSERIAL PRIMARY KEY,
    name VARCHAR(30) NOT NULL UNIQUE
);

-- 2. Departments
CREATE TABLE departments (
    id BIGSERIAL PRIMARY KEY,
    code VARCHAR(20) NOT NULL UNIQUE,
    name VARCHAR(120) NOT NULL,
    description TEXT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 3. Academic Years
CREATE TABLE academic_years (
    id BIGSERIAL PRIMARY KEY,
    year_label VARCHAR(20) NOT NULL UNIQUE,
    start_date DATE NOT NULL,
    end_date DATE NOT NULL,
    is_current BOOLEAN NOT NULL DEFAULT FALSE,
    CONSTRAINT chk_academic_year_dates CHECK (start_date < end_date)
);

-- 4. Semesters
CREATE TABLE semesters (
    id BIGSERIAL PRIMARY KEY,
    academic_year_id BIGINT NOT NULL REFERENCES academic_years(id) ON DELETE CASCADE,
    semester_number INT NOT NULL,
    name VARCHAR(60) NOT NULL,
    start_date DATE NOT NULL,
    end_date DATE NOT NULL,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    CONSTRAINT chk_semester_number CHECK (semester_number BETWEEN 1 AND 12),
    CONSTRAINT chk_semester_dates CHECK (start_date < end_date),
    CONSTRAINT uq_semester_year_num UNIQUE (academic_year_id, semester_number)
);

-- 5. Programs
CREATE TABLE programs (
    id BIGSERIAL PRIMARY KEY,
    department_id BIGINT NOT NULL REFERENCES departments(id) ON DELETE RESTRICT,
    code VARCHAR(20) NOT NULL UNIQUE,
    name VARCHAR(120) NOT NULL,
    degree_type VARCHAR(40) NOT NULL,
    duration_years INT NOT NULL DEFAULT 4,
    CONSTRAINT chk_program_duration CHECK (duration_years BETWEEN 1 AND 6)
);

-- 6. Sections
CREATE TABLE sections (
    id BIGSERIAL PRIMARY KEY,
    program_id BIGINT NOT NULL REFERENCES programs(id) ON DELETE RESTRICT,
    semester_id BIGINT NOT NULL REFERENCES semesters(id) ON DELETE RESTRICT,
    name VARCHAR(40) NOT NULL,
    student_strength INT NOT NULL,
    batch_year INT NOT NULL,
    CONSTRAINT chk_section_strength CHECK (student_strength > 0),
    CONSTRAINT uq_section_prog_sem_name UNIQUE (program_id, semester_id, name)
);

-- 7. Users
CREATE TABLE users (
    id BIGSERIAL PRIMARY KEY,
    email VARCHAR(150) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    full_name VARCHAR(120) NOT NULL,
    role_id BIGINT NOT NULL REFERENCES roles(id) ON DELETE RESTRICT,
    department_id BIGINT REFERENCES departments(id) ON DELETE SET NULL,
    section_id BIGINT REFERENCES sections(id) ON DELETE SET NULL,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 8. Faculty
CREATE TABLE faculty (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL UNIQUE REFERENCES users(id) ON DELETE CASCADE,
    department_id BIGINT NOT NULL REFERENCES departments(id) ON DELETE RESTRICT,
    employee_code VARCHAR(30) NOT NULL UNIQUE,
    designation VARCHAR(80) NOT NULL,
    max_weekly_hours INT NOT NULL DEFAULT 18,
    max_consecutive_hours INT NOT NULL DEFAULT 3,
    CONSTRAINT chk_faculty_hours CHECK (max_weekly_hours > 0 AND max_consecutive_hours > 0)
);

-- 9. Courses
CREATE TABLE courses (
    id BIGSERIAL PRIMARY KEY,
    department_id BIGINT NOT NULL REFERENCES departments(id) ON DELETE RESTRICT,
    code VARCHAR(20) NOT NULL UNIQUE,
    title VARCHAR(150) NOT NULL,
    credits INT NOT NULL DEFAULT 3,
    difficulty_level INT NOT NULL DEFAULT 3,
    is_elective BOOLEAN NOT NULL DEFAULT FALSE,
    CONSTRAINT chk_course_credits CHECK (credits BETWEEN 1 AND 10),
    CONSTRAINT chk_course_difficulty CHECK (difficulty_level BETWEEN 1 AND 5)
);

-- 10. Time Slots
CREATE TABLE time_slots (
    id BIGSERIAL PRIMARY KEY,
    day_of_week INT NOT NULL,
    slot_index INT NOT NULL,
    start_time TIME NOT NULL,
    end_time TIME NOT NULL,
    duration_minutes INT NOT NULL,
    is_break BOOLEAN NOT NULL DEFAULT FALSE,
    label VARCHAR(50),
    CONSTRAINT chk_day_of_week CHECK (day_of_week BETWEEN 1 AND 6),
    CONSTRAINT chk_slot_times CHECK (start_time < end_time),
    CONSTRAINT chk_slot_duration CHECK (duration_minutes > 0),
    CONSTRAINT uq_day_slot_index UNIQUE (day_of_week, slot_index)
);

-- 11. Rooms
CREATE TABLE rooms (
    id BIGSERIAL PRIMARY KEY,
    room_number VARCHAR(30) NOT NULL UNIQUE,
    name VARCHAR(100) NOT NULL,
    building VARCHAR(80) NOT NULL,
    floor INT NOT NULL DEFAULT 1,
    capacity INT NOT NULL,
    room_type VARCHAR(30) NOT NULL,
    is_available BOOLEAN NOT NULL DEFAULT TRUE,
    CONSTRAINT chk_room_capacity CHECK (capacity > 0),
    CONSTRAINT chk_room_type CHECK (room_type IN ('CLASSROOM', 'LAB', 'AUDITORIUM', 'SEMINAR_HALL'))
);

-- 12. Room Features
CREATE TABLE room_features (
    id BIGSERIAL PRIMARY KEY,
    name VARCHAR(60) NOT NULL UNIQUE,
    description VARCHAR(200)
);

-- 13. Room Feature Assignments (M:N)
CREATE TABLE room_feature_assignments (
    room_id BIGINT NOT NULL REFERENCES rooms(id) ON DELETE CASCADE,
    feature_id BIGINT NOT NULL REFERENCES room_features(id) ON DELETE CASCADE,
    PRIMARY KEY (room_id, feature_id)
);

-- 14. Course Offerings
CREATE TABLE course_offerings (
    id BIGSERIAL PRIMARY KEY,
    course_id BIGINT NOT NULL REFERENCES courses(id) ON DELETE RESTRICT,
    section_id BIGINT NOT NULL REFERENCES sections(id) ON DELETE RESTRICT,
    faculty_id BIGINT NOT NULL REFERENCES faculty(id) ON DELETE RESTRICT,
    sessions_per_week INT NOT NULL,
    duration_slots INT NOT NULL DEFAULT 1,
    session_type VARCHAR(20) NOT NULL,
    required_room_type VARCHAR(30) NOT NULL,
    preferred_slot_id BIGINT REFERENCES time_slots(id) ON DELETE SET NULL,
    CONSTRAINT chk_sessions_per_week CHECK (sessions_per_week BETWEEN 1 AND 10),
    CONSTRAINT chk_duration_slots CHECK (duration_slots BETWEEN 1 AND 4),
    CONSTRAINT chk_session_type CHECK (session_type IN ('LECTURE', 'LAB', 'TUTORIAL')),
    CONSTRAINT chk_required_room_type CHECK (required_room_type IN ('CLASSROOM', 'LAB', 'AUDITORIUM', 'SEMINAR_HALL')),
    CONSTRAINT uq_offering_course_section_type UNIQUE (course_id, section_id, session_type)
);

-- 15. Course Offering Required Features (M:N - strict 3NF)
CREATE TABLE course_offering_required_features (
    course_offering_id BIGINT NOT NULL REFERENCES course_offerings(id) ON DELETE CASCADE,
    feature_id BIGINT NOT NULL REFERENCES room_features(id) ON DELETE CASCADE,
    PRIMARY KEY (course_offering_id, feature_id)
);

-- 16. Faculty Availability
CREATE TABLE faculty_availability (
    id BIGSERIAL PRIMARY KEY,
    faculty_id BIGINT NOT NULL REFERENCES faculty(id) ON DELETE CASCADE,
    time_slot_id BIGINT NOT NULL REFERENCES time_slots(id) ON DELETE CASCADE,
    is_available BOOLEAN NOT NULL DEFAULT TRUE,
    reason VARCHAR(200),
    CONSTRAINT uq_faculty_availability UNIQUE (faculty_id, time_slot_id)
);

-- 17. Faculty Preferences
CREATE TABLE faculty_preferences (
    id BIGSERIAL PRIMARY KEY,
    faculty_id BIGINT NOT NULL REFERENCES faculty(id) ON DELETE CASCADE,
    time_slot_id BIGINT NOT NULL REFERENCES time_slots(id) ON DELETE CASCADE,
    preference_level VARCHAR(20) NOT NULL DEFAULT 'NEUTRAL',
    weight INT NOT NULL DEFAULT 5,
    CONSTRAINT chk_pref_level CHECK (preference_level IN ('PREFERRED', 'NEUTRAL', 'AVOID')),
    CONSTRAINT chk_pref_weight CHECK (weight BETWEEN 0 AND 100),
    CONSTRAINT uq_faculty_preference UNIQUE (faculty_id, time_slot_id)
);

-- 18. Scheduling Constraints
CREATE TABLE scheduling_constraints (
    id BIGSERIAL PRIMARY KEY,
    department_id BIGINT REFERENCES departments(id) ON DELETE CASCADE,
    constraint_code VARCHAR(60) NOT NULL,
    name VARCHAR(120) NOT NULL,
    constraint_type VARCHAR(10) NOT NULL,
    weight INT NOT NULL DEFAULT 10,
    is_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    description TEXT,
    CONSTRAINT chk_constraint_type CHECK (constraint_type IN ('HARD', 'SOFT')),
    CONSTRAINT chk_constraint_weight CHECK (weight >= 0),
    CONSTRAINT uq_constraint_scope_code UNIQUE (department_id, constraint_code)
);

-- 19. Timetables
CREATE TABLE timetables (
    id BIGSERIAL PRIMARY KEY,
    department_id BIGINT NOT NULL REFERENCES departments(id) ON DELETE RESTRICT,
    semester_id BIGINT NOT NULL REFERENCES semesters(id) ON DELETE RESTRICT,
    name VARCHAR(150) NOT NULL,
    status VARCHAR(30) NOT NULL DEFAULT 'DRAFT',
    solver_status VARCHAR(40),
    objective_score DOUBLE PRECISION,
    conflict_count INT NOT NULL DEFAULT 0,
    room_utilization_pct DOUBLE PRECISION,
    faculty_utilization_pct DOUBLE PRECISION,
    review_comments TEXT,
    created_by BIGINT REFERENCES users(id) ON DELETE SET NULL,
    approved_by BIGINT REFERENCES users(id) ON DELETE SET NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at TIMESTAMP,
    CONSTRAINT chk_timetable_status CHECK (status IN ('DRAFT', 'PENDING_APPROVAL', 'APPROVED', 'REJECTED', 'PUBLISHED'))
);

-- 20. Timetable Entries
CREATE TABLE timetable_entries (
    id BIGSERIAL PRIMARY KEY,
    timetable_id BIGINT NOT NULL REFERENCES timetables(id) ON DELETE CASCADE,
    course_offering_id BIGINT NOT NULL REFERENCES course_offerings(id) ON DELETE RESTRICT,
    room_id BIGINT NOT NULL REFERENCES rooms(id) ON DELETE RESTRICT,
    start_time_slot_id BIGINT NOT NULL REFERENCES time_slots(id) ON DELETE RESTRICT,
    duration_slots INT NOT NULL DEFAULT 1,
    entry_status VARCHAR(30) NOT NULL DEFAULT 'SCHEDULED',
    CONSTRAINT chk_entry_duration CHECK (duration_slots BETWEEN 1 AND 4),
    CONSTRAINT chk_entry_status CHECK (entry_status IN ('SCHEDULED', 'LOCKED', 'CONFLICT', 'CANCELLED'))
);

-- 21. Entry Slots (Multi-period occupancy table with DB-level conflict prevention)
CREATE TABLE entry_slots (
    id BIGSERIAL PRIMARY KEY,
    timetable_entry_id BIGINT NOT NULL REFERENCES timetable_entries(id) ON DELETE CASCADE,
    timetable_id BIGINT NOT NULL REFERENCES timetables(id) ON DELETE CASCADE,
    time_slot_id BIGINT NOT NULL REFERENCES time_slots(id) ON DELETE RESTRICT,
    room_id BIGINT NOT NULL REFERENCES rooms(id) ON DELETE RESTRICT,
    faculty_id BIGINT NOT NULL REFERENCES faculty(id) ON DELETE RESTRICT,
    section_id BIGINT NOT NULL REFERENCES sections(id) ON DELETE RESTRICT,
    slot_order INT NOT NULL DEFAULT 1,
    CONSTRAINT chk_slot_order CHECK (slot_order >= 1),
    CONSTRAINT uq_entry_slots_room UNIQUE (timetable_id, room_id, time_slot_id),
    CONSTRAINT uq_entry_slots_faculty UNIQUE (timetable_id, faculty_id, time_slot_id),
    CONSTRAINT uq_entry_slots_section UNIQUE (timetable_id, section_id, time_slot_id)
);

-- 22. Timetable Versions
CREATE TABLE timetable_versions (
    id BIGSERIAL PRIMARY KEY,
    timetable_id BIGINT NOT NULL REFERENCES timetables(id) ON DELETE CASCADE,
    version_number INT NOT NULL,
    status_at_snapshot VARCHAR(30) NOT NULL,
    objective_score DOUBLE PRECISION,
    change_summary TEXT,
    created_by BIGINT REFERENCES users(id) ON DELETE SET NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_timetable_version UNIQUE (timetable_id, version_number)
);

-- 23. Notifications
CREATE TABLE notifications (
    id BIGSERIAL PRIMARY KEY,
    recipient_user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    title VARCHAR(150) NOT NULL,
    message TEXT NOT NULL,
    notification_type VARCHAR(40) NOT NULL,
    reference_id BIGINT,
    is_read BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- ============================================================================
-- Performance Indexes
-- ============================================================================
CREATE INDEX idx_users_role ON users(role_id);
CREATE INDEX idx_users_dept ON users(department_id);
CREATE INDEX idx_sections_program_sem ON sections(program_id, semester_id);
CREATE INDEX idx_faculty_dept ON faculty(department_id);
CREATE INDEX idx_courses_dept ON courses(department_id);
CREATE INDEX idx_offerings_section ON course_offerings(section_id);
CREATE INDEX idx_offerings_faculty ON course_offerings(faculty_id);
CREATE INDEX idx_offerings_course ON course_offerings(course_id);
CREATE INDEX idx_faculty_avail_faculty ON faculty_availability(faculty_id);
CREATE INDEX idx_faculty_pref_faculty ON faculty_preferences(faculty_id);
CREATE INDEX idx_timetables_dept_sem ON timetables(department_id, semester_id);
CREATE INDEX idx_entries_timetable ON timetable_entries(timetable_id);
CREATE INDEX idx_entries_offering ON timetable_entries(course_offering_id);
CREATE INDEX idx_entry_slots_timetable ON entry_slots(timetable_id);
CREATE INDEX idx_entry_slots_faculty ON entry_slots(faculty_id, time_slot_id);
CREATE INDEX idx_entry_slots_section ON entry_slots(section_id, time_slot_id);
CREATE INDEX idx_entry_slots_room ON entry_slots(room_id, time_slot_id);
CREATE INDEX idx_notifications_recipient ON notifications(recipient_user_id, is_read);

-- ============================================================================
-- V2__seed_data.sql
-- Realistic Sample University Data
-- Demo password for all seeded accounts: password123
-- BCrypt hash: $2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy
-- ============================================================================

-- 1. Roles
INSERT INTO roles (id, name) VALUES
(1, 'ADMIN'),
(2, 'HOD'),
(3, 'FACULTY'),
(4, 'STUDENT');

-- 2. Departments (2 departments)
INSERT INTO departments (id, code, name, description) VALUES
(1, 'CSE', 'Computer Science and Engineering', 'Department of Computer Science, AI, and Software Systems'),
(2, 'ECE', 'Electronics and Communication Engineering', 'Department of VLSI, Embedded Systems, and Signal Processing');

-- 3. Academic Year
INSERT INTO academic_years (id, year_label, start_date, end_date, is_current) VALUES
(1, '2026-2027', '2026-08-01', '2027-05-31', TRUE);

-- 4. Semesters (2 semesters)
INSERT INTO semesters (id, academic_year_id, semester_number, name, start_date, end_date, is_active) VALUES
(1, 1, 1, 'Fall 2026 - Semester 1', '2026-08-01', '2026-12-15', TRUE),
(2, 1, 3, 'Fall 2026 - Semester 3', '2026-08-01', '2026-12-15', TRUE);

-- 5. Programs (2 programs)
INSERT INTO programs (id, department_id, code, name, degree_type, duration_years) VALUES
(1, 1, 'BTECH-CSE', 'B.Tech Computer Science and Engineering', 'B.Tech', 4),
(2, 2, 'BTECH-ECE', 'B.Tech Electronics and Communication Engineering', 'B.Tech', 4);

-- 6. Sections (4 sections)
INSERT INTO sections (id, program_id, semester_id, name, student_strength, batch_year) VALUES
(1, 1, 1, 'CSE-1A', 55, 2026),
(2, 1, 2, 'CSE-3A', 58, 2025),
(3, 2, 1, 'ECE-1A', 50, 2026),
(4, 2, 2, 'ECE-3A', 48, 2025);

-- 7. Users (Admin, 2 HODs, 12 Faculty, 2 Students)
INSERT INTO users (id, email, password_hash, full_name, role_id, department_id, section_id) VALUES
(1,  'admin@university.edu',     '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy', 'Dr. Rajeshwari Menon', 1, NULL, NULL),
(2,  'hod.cse@university.edu',   '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy', 'Dr. Arvind Kumar',     2, 1,    NULL),
(3,  'hod.ece@university.edu',   '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy', 'Dr. Meera Nair',       2, 2,    NULL),
-- 6 CSE Faculty
(4,  'f.sharma@university.edu',  '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy', 'Prof. Vikram Sharma',  3, 1,    NULL),
(5,  'f.iyer@university.edu',    '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy', 'Dr. Kavitha Iyer',     3, 1,    NULL),
(6,  'f.verma@university.edu',   '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy', 'Prof. Rohan Verma',    3, 1,    NULL),
(7,  'f.das@university.edu',     '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy', 'Dr. Ananya Das',       3, 1,    NULL),
(8,  'f.patel@university.edu',   '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy', 'Prof. Siddharth Patel',3, 1,    NULL),
(9,  'f.kapoor@university.edu',  '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy', 'Dr. Neha Kapoor',      3, 1,    NULL),
-- 6 ECE Faculty
(10, 'f.rao@university.edu',     '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy', 'Dr. Suresh Rao',       3, 2,    NULL),
(11, 'f.bose@university.edu',    '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy', 'Prof. Priya Bose',     3, 2,    NULL),
(12, 'f.singh@university.edu',   '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy', 'Dr. Harpreet Singh',   3, 2,    NULL),
(13, 'f.joshi@university.edu',   '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy', 'Prof. Deepa Joshi',    3, 2,    NULL),
(14, 'f.malhotra@university.edu','$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy', 'Dr. Nikhil Malhotra',  3, 2,    NULL),
(15, 'f.reddy@university.edu',   '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy', 'Prof. Lakshmi Reddy',  3, 2,    NULL),
-- 2 Students
(16, 'student.cse@university.edu','$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy','Aarav Mehta',          4, 1,    1),
(17, 'student.ece@university.edu','$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy','Diya Kulkarni',        4, 2,    3);

-- 8. Faculty (12 faculty members)
INSERT INTO faculty (id, user_id, department_id, employee_code, designation, max_weekly_hours, max_consecutive_hours) VALUES
(1,  4,  1, 'FAC-CSE-01', 'Professor',           16, 3),
(2,  5,  1, 'FAC-CSE-02', 'Associate Professor', 18, 3),
(3,  6,  1, 'FAC-CSE-03', 'Assistant Professor', 18, 3),
(4,  7,  1, 'FAC-CSE-04', 'Professor',           16, 2),
(5,  8,  1, 'FAC-CSE-05', 'Assistant Professor', 20, 3),
(6,  9,  1, 'FAC-CSE-06', 'Associate Professor', 18, 3),
(7,  10, 2, 'FAC-ECE-01', 'Professor',           16, 3),
(8,  11, 2, 'FAC-ECE-02', 'Associate Professor', 18, 3),
(9,  12, 2, 'FAC-ECE-03', 'Professor',           16, 2),
(10, 13, 2, 'FAC-ECE-04', 'Assistant Professor', 20, 3),
(11, 14, 2, 'FAC-ECE-05', 'Associate Professor', 18, 3),
(12, 15, 2, 'FAC-ECE-06', 'Assistant Professor', 20, 3);

-- 9. Courses (10 courses: 5 CSE, 5 ECE)
INSERT INTO courses (id, department_id, code, title, credits, difficulty_level, is_elective) VALUES
(1,  1, 'CS101', 'Programming Fundamentals',       4, 3, FALSE),
(2,  1, 'CS102', 'Discrete Mathematics',           4, 4, FALSE),
(3,  1, 'CS201', 'Data Structures & Algorithms',   4, 5, FALSE),
(4,  1, 'CS202', 'Database Management Systems',    4, 4, FALSE),
(5,  1, 'CS203', 'Operating Systems',              4, 5, FALSE),
(6,  2, 'EC101', 'Basic Electronics',              4, 3, FALSE),
(7,  2, 'EC102', 'Network Theory',                 4, 4, FALSE),
(8,  2, 'EC201', 'Digital Signal Processing',      4, 5, FALSE),
(9,  2, 'EC202', 'Microprocessors & Interfacing',  4, 4, FALSE),
(10, 2, 'EC203', 'Analog & Digital Communication', 4, 4, FALSE);

-- 10. Rooms (8 Classrooms + 3 Laboratories = 11 rooms)
INSERT INTO rooms (id, room_number, name, building, floor, capacity, room_type, is_available) VALUES
(1,  'LH-101', 'Lecture Hall 101',     'Academic Block A', 1, 70, 'CLASSROOM', TRUE),
(2,  'LH-102', 'Lecture Hall 102',     'Academic Block A', 1, 70, 'CLASSROOM', TRUE),
(3,  'LH-103', 'Lecture Hall 103',     'Academic Block A', 1, 65, 'CLASSROOM', TRUE),
(4,  'LH-201', 'Lecture Hall 201',     'Academic Block A', 2, 65, 'CLASSROOM', TRUE),
(5,  'LH-202', 'Lecture Hall 202',     'Academic Block A', 2, 60, 'CLASSROOM', TRUE),
(6,  'LH-203', 'Lecture Hall 203',     'Academic Block B', 2, 60, 'CLASSROOM', TRUE),
(7,  'LH-301', 'Lecture Hall 301',     'Academic Block B', 3, 60, 'CLASSROOM', TRUE),
(8,  'LH-302', 'Lecture Hall 302',     'Academic Block B', 3, 55, 'CLASSROOM', TRUE),
(9,  'CS-LAB1','Computing Systems Lab','Innovation Center',1, 65, 'LAB',       TRUE),
(10, 'CS-LAB2','Database & AI Lab',    'Innovation Center',2, 65, 'LAB',       TRUE),
(11, 'EC-LAB1','Electronics & VLSI Lab','Engineering Block',1,60, 'LAB',       TRUE);

-- 11. Room Features
INSERT INTO room_features (id, name, description) VALUES
(1, 'PROJECTOR',             'HD Ceiling Projector and Screen'),
(2, 'SMARTBOARD',            'Interactive Digital Whiteboard'),
(3, 'COMPUTER_WORKSTATIONS', '60+ Linux/Windows Workstations'),
(4, 'ELECTRONICS_BENCH',     'Oscilloscopes, Function Generators & FPGA Kits'),
(5, 'AUDIO_SYSTEM',          'Podium Microphone and PA System');

-- 12. Room Feature Assignments
INSERT INTO room_feature_assignments (room_id, feature_id) VALUES
(1,1),(1,2),(1,5),
(2,1),(2,5),
(3,1),(3,2),
(4,1),(4,5),
(5,1),
(6,1),(6,2),
(7,1),
(8,1),
(9,1),(9,3),
(10,1),(10,2),(10,3),
(11,1),(11,4);

-- 13. Time Slots (Monday=1 to Saturday=6, 7 teaching slots + 1 lunch break per day)
INSERT INTO time_slots (id, day_of_week, slot_index, start_time, end_time, duration_minutes, is_break, label) VALUES
-- Monday (1)
(1,  1, 1, '09:00', '10:00', 60, FALSE, 'Mon P1'),
(2,  1, 2, '10:00', '11:00', 60, FALSE, 'Mon P2'),
(3,  1, 3, '11:00', '12:00', 60, FALSE, 'Mon P3'),
(4,  1, 4, '12:00', '13:00', 60, TRUE,  'Lunch Break'),
(5,  1, 5, '13:00', '14:00', 60, FALSE, 'Mon P4'),
(6,  1, 6, '14:00', '15:00', 60, FALSE, 'Mon P5'),
(7,  1, 7, '15:00', '16:00', 60, FALSE, 'Mon P6'),
-- Tuesday (2)
(8,  2, 1, '09:00', '10:00', 60, FALSE, 'Tue P1'),
(9,  2, 2, '10:00', '11:00', 60, FALSE, 'Tue P2'),
(10, 2, 3, '11:00', '12:00', 60, FALSE, 'Tue P3'),
(11, 2, 4, '12:00', '13:00', 60, TRUE,  'Lunch Break'),
(12, 2, 5, '13:00', '14:00', 60, FALSE, 'Tue P4'),
(13, 2, 6, '14:00', '15:00', 60, FALSE, 'Tue P5'),
(14, 2, 7, '15:00', '16:00', 60, FALSE, 'Tue P6'),
-- Wednesday (3)
(15, 3, 1, '09:00', '10:00', 60, FALSE, 'Wed P1'),
(16, 3, 2, '10:00', '11:00', 60, FALSE, 'Wed P2'),
(17, 3, 3, '11:00', '12:00', 60, FALSE, 'Wed P3'),
(18, 3, 4, '12:00', '13:00', 60, TRUE,  'Lunch Break'),
(19, 3, 5, '13:00', '14:00', 60, FALSE, 'Wed P4'),
(20, 3, 6, '14:00', '15:00', 60, FALSE, 'Wed P5'),
(21, 3, 7, '15:00', '16:00', 60, FALSE, 'Wed P6'),
-- Thursday (4)
(22, 4, 1, '09:00', '10:00', 60, FALSE, 'Thu P1'),
(23, 4, 2, '10:00', '11:00', 60, FALSE, 'Thu P2'),
(24, 4, 3, '11:00', '12:00', 60, FALSE, 'Thu P3'),
(25, 4, 4, '12:00', '13:00', 60, TRUE,  'Lunch Break'),
(26, 4, 5, '13:00', '14:00', 60, FALSE, 'Thu P4'),
(27, 4, 6, '14:00', '15:00', 60, FALSE, 'Thu P5'),
(28, 4, 7, '15:00', '16:00', 60, FALSE, 'Thu P6'),
-- Friday (5)
(29, 5, 1, '09:00', '10:00', 60, FALSE, 'Fri P1'),
(30, 5, 2, '10:00', '11:00', 60, FALSE, 'Fri P2'),
(31, 5, 3, '11:00', '12:00', 60, FALSE, 'Fri P3'),
(32, 5, 4, '12:00', '13:00', 60, TRUE,  'Lunch Break'),
(33, 5, 5, '13:00', '14:00', 60, FALSE, 'Fri P4'),
(34, 5, 6, '14:00', '15:00', 60, FALSE, 'Fri P5'),
(35, 5, 7, '15:00', '16:00', 60, FALSE, 'Fri P6'),
-- Saturday (6)
(36, 6, 1, '09:00', '10:00', 60, FALSE, 'Sat P1'),
(37, 6, 2, '10:00', '11:00', 60, FALSE, 'Sat P2'),
(38, 6, 3, '11:00', '12:00', 60, FALSE, 'Sat P3'),
(39, 6, 4, '12:00', '13:00', 60, TRUE,  'Lunch Break');

-- 14. Course Offerings (Lectures + 2-slot Labs across all 4 sections)
INSERT INTO course_offerings (id, course_id, section_id, faculty_id, sessions_per_week, duration_slots, session_type, required_room_type) VALUES
-- CSE-1A (Semester 1)
(1,  1, 1, 1, 3, 1, 'LECTURE', 'CLASSROOM'),
(2,  1, 1, 3, 1, 2, 'LAB',     'LAB'),
(3,  2, 1, 2, 3, 1, 'LECTURE', 'CLASSROOM'),
-- CSE-3A (Semester 3)
(4,  3, 2, 4, 3, 1, 'LECTURE', 'CLASSROOM'),
(5,  3, 2, 5, 1, 2, 'LAB',     'LAB'),
(6,  4, 2, 5, 3, 1, 'LECTURE', 'CLASSROOM'),
(7,  4, 2, 6, 1, 2, 'LAB',     'LAB'),
(8,  5, 2, 6, 3, 1, 'LECTURE', 'CLASSROOM'),
-- ECE-1A (Semester 1)
(9,  6, 3, 7, 3, 1, 'LECTURE', 'CLASSROOM'),
(10, 6, 3, 8, 1, 2, 'LAB',     'LAB'),
(11, 7, 3, 8, 3, 1, 'LECTURE', 'CLASSROOM'),
-- ECE-3A (Semester 3)
(12, 8, 4, 9,  3, 1, 'LECTURE', 'CLASSROOM'),
(13, 9, 4, 10, 3, 1, 'LECTURE', 'CLASSROOM'),
(14, 9, 4, 11, 1, 2, 'LAB',     'LAB'),
(15, 10,4, 12, 3, 1, 'LECTURE', 'CLASSROOM');

-- 15. Course Offering Required Features
INSERT INTO course_offering_required_features (course_offering_id, feature_id) VALUES
(1, 1),
(2, 3),
(4, 1),
(5, 3),
(7, 3),
(10, 4),
(14, 4);

-- 16. Sample Faculty Availability (a few realistic unavailable slots)
INSERT INTO faculty_availability (faculty_id, time_slot_id, is_available, reason) VALUES
(1, 36, FALSE, 'Departmental Research Committee'),
(4, 1,  FALSE, 'External PhD Viva'),
(7, 37, FALSE, 'Industry Advisory Board');

-- 17. Sample Faculty Preferences
INSERT INTO faculty_preferences (faculty_id, time_slot_id, preference_level, weight) VALUES
(1, 1,  'PREFERRED', 10),
(1, 2,  'PREFERRED', 10),
(2, 8,  'PREFERRED', 10),
(4, 15, 'PREFERRED', 10),
(5, 7,  'AVOID',     8),
(7, 2,  'PREFERRED', 10);

-- 18. Default Global Scheduling Constraints
INSERT INTO scheduling_constraints (department_id, constraint_code, name, constraint_type, weight, is_enabled, description) VALUES
(NULL, 'NO_FACULTY_OVERLAP',     'No Faculty Overlap',               'HARD', 100, TRUE, 'A faculty member cannot teach two classes simultaneously'),
(NULL, 'NO_ROOM_OVERLAP',        'No Room Overlap',                  'HARD', 100, TRUE, 'A room cannot host two classes simultaneously'),
(NULL, 'NO_SECTION_OVERLAP',     'No Section Overlap',               'HARD', 100, TRUE, 'A student section cannot attend two classes simultaneously'),
(NULL, 'ROOM_CAPACITY',          'Room Capacity Compliance',         'HARD', 100, TRUE, 'Room capacity must be >= section student strength'),
(NULL, 'FACULTY_AVAILABILITY',   'Respect Faculty Availability',     'HARD', 100, TRUE, 'Never schedule faculty during unavailable time slots'),
(NULL, 'ROOM_TYPE_AND_FEATURES', 'Room Type & Required Features',    'HARD', 100, TRUE, 'Labs must use labs and rooms must have all required equipment'),
(NULL, 'MIN_STUDENT_GAPS',       'Minimize Student Gaps',            'SOFT', 15,  TRUE, 'Minimize idle gaps between classes for student sections'),
(NULL, 'MIN_FACULTY_OVERLOAD',   'Minimize Consecutive Teaching',    'SOFT', 20,  TRUE, 'Avoid scheduling more than max consecutive hours for faculty'),
(NULL, 'FACULTY_PREFERENCES',    'Respect Faculty Preferences',      'SOFT', 12,  TRUE, 'Prefer faculty preferred slots and penalize avoided slots'),
(NULL, 'EVEN_SUBJECT_SPREAD',    'Even Weekly Subject Distribution', 'SOFT', 18,  TRUE, 'Avoid scheduling multiple lectures of the same course on the same day'),
(NULL, 'AVOID_CONSECUTIVE_HARD', 'Spread Difficult Subjects',        'SOFT', 10,  TRUE, 'Avoid consecutive high-difficulty (level >= 4) courses'),
(NULL, 'MAX_ROOM_UTILIZATION',   'Maximize Room Utilization',        'SOFT', 8,   TRUE, 'Prefer tightly fitting rooms to avoid wasting large lecture halls'),
(NULL, 'AVOID_EARLY_LATE',       'Avoid Early/Late Slots',           'SOFT', 6,   TRUE, 'Lightly penalize last slot of the day or Saturday slots'),
(NULL, 'DISTRIBUTE_LABS',        'Distribute Laboratory Sessions',   'SOFT', 12,  TRUE, 'Prefer afternoon slots for multi-period laboratory sessions');

-- Sync sequences with explicit IDs
SELECT setval('roles_id_seq', (SELECT MAX(id) FROM roles));
SELECT setval('departments_id_seq', (SELECT MAX(id) FROM departments));
SELECT setval('academic_years_id_seq', (SELECT MAX(id) FROM academic_years));
SELECT setval('semesters_id_seq', (SELECT MAX(id) FROM semesters));
SELECT setval('programs_id_seq', (SELECT MAX(id) FROM programs));
SELECT setval('sections_id_seq', (SELECT MAX(id) FROM sections));
SELECT setval('users_id_seq', (SELECT MAX(id) FROM users));
SELECT setval('faculty_id_seq', (SELECT MAX(id) FROM faculty));
SELECT setval('courses_id_seq', (SELECT MAX(id) FROM courses));
SELECT setval('rooms_id_seq', (SELECT MAX(id) FROM rooms));
SELECT setval('room_features_id_seq', (SELECT MAX(id) FROM room_features));
SELECT setval('time_slots_id_seq', (SELECT MAX(id) FROM time_slots));
SELECT setval('course_offerings_id_seq', (SELECT MAX(id) FROM course_offerings));

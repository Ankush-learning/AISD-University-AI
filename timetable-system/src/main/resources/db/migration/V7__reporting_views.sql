-- ============================================================================
-- V7__reporting_views.sql
-- Ready-to-query SQL Views for pgAdmin 4 ("View/Edit Data -> All Rows")
-- ============================================================================

CREATE OR REPLACE VIEW v_live_timetable_schedule AS
SELECT
    t.id AS timetable_id,
    t.name AS timetable_name,
    t.status AS timetable_status,
    d.code AS department_code,
    sem.name AS semester_name,
    CASE ts.day_of_week
        WHEN 1 THEN 'Monday'
        WHEN 2 THEN 'Tuesday'
        WHEN 3 THEN 'Wednesday'
        WHEN 4 THEN 'Thursday'
        WHEN 5 THEN 'Friday'
        WHEN 6 THEN 'Saturday'
        ELSE ts.day_of_week::text
    END AS day_name,
    ts.day_of_week,
    ts.slot_index,
    ts.start_time,
    ts.end_time,
    sec.name AS section_name,
    c.code AS course_code,
    c.title AS course_title,
    co.session_type,
    u.full_name AS faculty_name,
    r.room_number,
    r.building,
    te.duration_slots,
    es.slot_order
FROM entry_slots es
JOIN timetables t ON t.id = es.timetable_id
JOIN departments d ON d.id = t.department_id
JOIN semesters sem ON sem.id = t.semester_id
JOIN timetable_entries te ON te.id = es.timetable_entry_id
JOIN course_offerings co ON co.id = te.course_offering_id
JOIN courses c ON c.id = co.course_id
JOIN sections sec ON sec.id = es.section_id
JOIN faculty f ON f.id = es.faculty_id
JOIN users u ON u.id = f.user_id
JOIN rooms r ON r.id = es.room_id
JOIN time_slots ts ON ts.id = es.time_slot_id
ORDER BY t.id, ts.day_of_week, ts.slot_index, sec.name;

CREATE OR REPLACE VIEW v_faculty_overview AS
SELECT
    f.id AS faculty_id,
    f.employee_code,
    u.full_name,
    u.email,
    d.code AS department_code,
    f.designation,
    f.max_weekly_hours,
    f.max_consecutive_hours,
    COALESCE((
        SELECT string_agg(c.code, ', ' ORDER BY c.code)
        FROM faculty_course_qualifications fcq
        JOIN courses c ON c.id = fcq.course_id
        WHERE fcq.faculty_id = f.id
    ), '') AS qualified_courses,
    (
        SELECT COUNT(*)
        FROM faculty_availability fa
        WHERE fa.faculty_id = f.id AND fa.is_available = FALSE
    ) AS unavailable_slot_count,
    (
        SELECT COUNT(*)
        FROM faculty_preferences fp
        WHERE fp.faculty_id = f.id AND fp.preference_level = 'PREFERRED'
    ) AS preferred_slot_count
FROM faculty f
JOIN users u ON u.id = f.user_id
JOIN departments d ON d.id = f.department_id
ORDER BY f.id;

CREATE OR REPLACE VIEW v_room_utilization AS
SELECT
    t.id AS timetable_id,
    t.name AS timetable_name,
    r.id AS room_id,
    r.room_number,
    r.building,
    r.room_type,
    r.capacity,
    r.is_available,
    COALESCE((
        SELECT string_agg(rf.name, ', ' ORDER BY rf.name)
        FROM room_feature_assignments rfa
        JOIN room_features rf ON rf.id = rfa.feature_id
        WHERE rfa.room_id = r.id
    ), '') AS equipment_features,
    COUNT(es.id) AS occupied_slots,
    ROUND(
        100.0 * COUNT(es.id) / NULLIF((SELECT COUNT(*) FROM time_slots WHERE is_break = FALSE), 0),
        2
    ) AS utilization_pct
FROM timetables t
CROSS JOIN rooms r
LEFT JOIN entry_slots es ON es.timetable_id = t.id AND es.room_id = r.id
GROUP BY t.id, t.name, r.id, r.room_number, r.building, r.room_type, r.capacity, r.is_available
ORDER BY t.id, occupied_slots DESC, r.room_number;

CREATE OR REPLACE VIEW v_agent_audit_summary AS
SELECT
    a.id,
    a.run_id,
    a.workflow_type,
    a.execution_mode,
    a.status,
    a.actor_email,
    a.actor_role,
    d.code AS department_code,
    a.timetable_id,
    a.proposed_action_type,
    a.human_decision,
    a.decided_by_email,
    a.clarification_question,
    a.total_duration_ms,
    a.created_at,
    a.decided_at
FROM agent_audit_logs a
LEFT JOIN departments d ON d.id = a.department_id
ORDER BY a.created_at DESC;

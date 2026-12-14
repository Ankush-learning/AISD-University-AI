-- ============================================================================
-- Sample SQL Queries: Faculty, Section, Room Timetables & Conflict Audits
-- ============================================================================

-- 1. Retrieve Weekly Timetable for a Specific Section (e.g., section_id = 2, timetable_id = 1)
SELECT
    ts.day_of_week,
    ts.slot_index,
    ts.start_time,
    ts.end_time,
    c.code AS course_code,
    c.title AS course_title,
    co.session_type,
    u.full_name AS faculty_name,
    r.room_number,
    r.building,
    te.duration_slots,
    es.slot_order
FROM entry_slots es
JOIN timetable_entries te ON te.id = es.timetable_entry_id
JOIN course_offerings co ON co.id = te.course_offering_id
JOIN courses c ON c.id = co.course_id
JOIN faculty f ON f.id = es.faculty_id
JOIN users u ON u.id = f.user_id
JOIN rooms r ON r.id = es.room_id
JOIN time_slots ts ON ts.id = es.time_slot_id
WHERE es.timetable_id = 1
  AND es.section_id = 2
ORDER BY ts.day_of_week, ts.slot_index;

-- 2. Retrieve Weekly Timetable for a Specific Faculty Member (e.g., faculty_id = 5)
SELECT
    ts.day_of_week,
    ts.start_time,
    ts.end_time,
    s.name AS section_name,
    c.code AS course_code,
    c.title AS course_title,
    co.session_type,
    r.room_number,
    r.building
FROM entry_slots es
JOIN timetable_entries te ON te.id = es.timetable_entry_id
JOIN course_offerings co ON co.id = te.course_offering_id
JOIN courses c ON c.id = co.course_id
JOIN sections s ON s.id = es.section_id
JOIN rooms r ON r.id = es.room_id
JOIN time_slots ts ON ts.id = es.time_slot_id
WHERE es.timetable_id = 1
  AND es.faculty_id = 5
ORDER BY ts.day_of_week, ts.slot_index;

-- 3. Retrieve Weekly Schedule for a Specific Room/Laboratory (e.g., room_id = 9)
SELECT
    ts.day_of_week,
    ts.start_time,
    ts.end_time,
    s.name AS section_name,
    c.code AS course_code,
    u.full_name AS faculty_name,
    co.session_type
FROM entry_slots es
JOIN timetable_entries te ON te.id = es.timetable_entry_id
JOIN course_offerings co ON co.id = te.course_offering_id
JOIN courses c ON c.id = co.course_id
JOIN sections s ON s.id = es.section_id
JOIN faculty f ON f.id = es.faculty_id
JOIN users u ON u.id = f.user_id
JOIN time_slots ts ON ts.id = es.time_slot_id
WHERE es.timetable_id = 1
  AND es.room_id = 9
ORDER BY ts.day_of_week, ts.slot_index;

-- 4. Room Utilization Report for a Timetable
SELECT
    r.room_number,
    r.room_type,
    r.capacity,
    COUNT(es.id) AS occupied_slots,
    (SELECT COUNT(*) FROM time_slots WHERE is_break = FALSE) AS total_teaching_slots,
    ROUND(100.0 * COUNT(es.id) / NULLIF((SELECT COUNT(*) FROM time_slots WHERE is_break = FALSE), 0), 2) AS utilization_pct
FROM rooms r
LEFT JOIN entry_slots es ON es.room_id = r.id AND es.timetable_id = 1
GROUP BY r.id, r.room_number, r.room_type, r.capacity
ORDER BY utilization_pct DESC;

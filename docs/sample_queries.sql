-- ============================================================================
-- Preloaded pgAdmin 4 Queries for UniSchedule AI (timetable_db)
-- Open this file in pgAdmin 4 Query Tool (Folder icon -> Open File),
-- highlight any query, and press F5 (or Execute) to run it.
-- ============================================================================

-- 1. Quick-View All Key Tables (Same style as pgAdmin View/Edit Data tabs)
SELECT * FROM public.timetables ORDER BY id ASC;
SELECT * FROM public.departments ORDER BY id ASC;
SELECT * FROM public.courses ORDER BY id ASC;
SELECT * FROM public.rooms ORDER BY id ASC;
SELECT * FROM public.sections ORDER BY id ASC;
SELECT * FROM public.users ORDER BY id ASC;
SELECT * FROM public.agent_audit_logs ORDER BY created_at DESC;
SELECT * FROM public.reallocation_requests ORDER BY created_at DESC;

-- 2. Preloaded SQL Views (Also right-clickable under Schemas -> public -> Views -> View/Edit Data -> All Rows)
SELECT * FROM public.v_live_timetable_schedule;
SELECT * FROM public.v_faculty_overview;
SELECT * FROM public.v_room_utilization;
SELECT * FROM public.v_agent_audit_summary;

-- 3. Weekly Timetable for a Specific Section (e.g., CSE-3A, section_id = 2)
SELECT
    day_name,
    start_time,
    end_time,
    course_code,
    course_title,
    session_type,
    faculty_name,
    room_number,
    building,
    duration_slots
FROM public.v_live_timetable_schedule
WHERE section_name = 'CSE-3A'
ORDER BY timetable_id, day_of_week, slot_index;

-- 4. Weekly Timetable for a Specific Faculty Member (e.g., Dr. Ananya Das)
SELECT
    timetable_name,
    day_name,
    start_time,
    end_time,
    section_name,
    course_code,
    course_title,
    session_type,
    room_number,
    building
FROM public.v_live_timetable_schedule
WHERE faculty_name = 'Dr. Ananya Das'
ORDER BY timetable_id, day_of_week, slot_index;

-- 5. Weekly Schedule for a Specific Room / Laboratory (e.g., CS-LAB1)
SELECT
    timetable_name,
    day_name,
    start_time,
    end_time,
    section_name,
    course_code,
    faculty_name,
    session_type
FROM public.v_live_timetable_schedule
WHERE room_number = 'CS-LAB1'
ORDER BY timetable_id, day_of_week, slot_index;

-- 6. Row Count Overview Across Every Table in timetable_db
SELECT
    table_name,
    (xpath('/row/cnt/text()', query_to_xml(format('SELECT count(*) AS cnt FROM public.%I', table_name), false, true, '')))[1]::text::int AS row_count
FROM information_schema.tables
WHERE table_schema = 'public'
  AND table_type = 'BASE TABLE'
ORDER BY table_name;

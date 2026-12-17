import os
from fastapi.testclient import TestClient

from app.agent_graph import AgentExecuteRequest, run_agent_workflow
from app.main import app
from app.models import (
    CourseOfferingInput,
    FacultyInput,
    RoomInput,
    ScheduleRequest,
    SectionInput,
    TimeSlotInput,
)

client = TestClient(app)


def _mini_ctx() -> ScheduleRequest:
    return ScheduleRequest(
        department_id=1,
        semester_id=1,
        time_slots=[
            TimeSlotInput(id=1, day_of_week=1, slot_index=1, start_time="09:00", end_time="10:00", duration_minutes=60, is_break=False),
        ],
        rooms=[RoomInput(id=1, room_number="LH-101", capacity=60, room_type="CLASSROOM")],
        sections=[SectionInput(id=1, name="CSE-3A", student_strength=40)],
        faculty=[FacultyInput(id=1, name="Prof. A", department_id=1, qualified_course_ids=[1])],
        course_offerings=[
            CourseOfferingInput(
                id=1, course_id=1, course_code="CS101", course_title="Intro",
                section_id=1, faculty_id=1, sessions_per_week=1, duration_slots=1,
                session_type="LECTURE", required_room_type="CLASSROOM",
            )
        ],
    )


def test_health_is_public_without_internal_token(monkeypatch):
    monkeypatch.delenv("SCHEDULER_INTERNAL_TOKEN", raising=False)
    resp = client.get("/health")
    assert resp.status_code == 200
    assert resp.json()["status"] == "UP"


def test_api_fails_closed_when_internal_token_not_configured(monkeypatch):
    monkeypatch.delenv("SCHEDULER_INTERNAL_TOKEN", raising=False)
    resp = client.get("/api/v1/agent/capabilities")
    assert resp.status_code == 503


def test_api_rejects_missing_or_wrong_internal_token_and_accepts_valid(monkeypatch):
    monkeypatch.setenv("SCHEDULER_INTERNAL_TOKEN", "unit-test-shared-secret-token")

    assert client.get("/api/v1/agent/capabilities").status_code == 401
    assert client.get(
        "/api/v1/agent/capabilities",
        headers={"X-Internal-Token": "wrong-token"},
    ).status_code == 401

    ok = client.get(
        "/api/v1/agent/capabilities",
        headers={"X-Internal-Token": "unit-test-shared-secret-token"},
    )
    assert ok.status_code == 200
    assert ok.json()["human_in_the_loop_enforced"] is True


def test_omitted_actor_role_defaults_to_unauthorized_and_is_blocked(monkeypatch):
    monkeypatch.setenv("SCHEDULER_INTERNAL_TOKEN", "unit-test-shared-secret-token")
    ctx = _mini_ctx()

    req = AgentExecuteRequest(prompt="Generate a timetable", schedule_context=ctx)
    assert req.actor_role == "UNAUTHORIZED"

    direct_res = run_agent_workflow(req)
    assert direct_res.status == "BLOCKED_BY_GUARDRAIL"
    assert direct_res.proposed_action is None

    http_res = client.post(
        "/api/v1/agent/execute",
        headers={"X-Internal-Token": "unit-test-shared-secret-token"},
        json={"prompt": "Generate a timetable", "schedule_context": ctx.model_dump()},
    )
    assert http_res.status_code == 200
    assert http_res.json()["status"] == "BLOCKED_BY_GUARDRAIL"
    assert http_res.json()["proposed_action"] is None

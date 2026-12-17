import json
from typing import Any, Dict, List

from app.agent_graph import AgentExecuteRequest, MAX_AGENT_STEPS, run_agent_workflow
from app.llm_client import BaseLLMClient, LLMClientError, LLMResponse, LLMToolCall
from app.models import (
    CourseOfferingInput,
    FacultyInput,
    RoomInput,
    ScheduleRequest,
    SectionInput,
    TimeSlotInput,
)
from app.solver import solve_timetable


def _sample_ctx() -> ScheduleRequest:
    slots = [
        TimeSlotInput(id=1, day_of_week=1, slot_index=1, start_time="09:00", end_time="10:00", duration_minutes=60, is_break=False),
        TimeSlotInput(id=2, day_of_week=1, slot_index=2, start_time="10:00", end_time="11:00", duration_minutes=60, is_break=False),
        TimeSlotInput(id=3, day_of_week=1, slot_index=3, start_time="11:00", end_time="12:00", duration_minutes=60, is_break=True),
        TimeSlotInput(id=4, day_of_week=2, slot_index=1, start_time="09:00", end_time="10:00", duration_minutes=60, is_break=False),
        TimeSlotInput(id=5, day_of_week=2, slot_index=2, start_time="10:00", end_time="11:00", duration_minutes=60, is_break=False),
    ]
    return ScheduleRequest(
        department_id=1,
        semester_id=1,
        time_slots=slots,
        rooms=[
            RoomInput(id=1, room_number="LH-101", capacity=60, room_type="CLASSROOM", feature_ids=[1]),
            RoomInput(id=2, room_number="LH-102", capacity=60, room_type="CLASSROOM", feature_ids=[1]),
        ],
        sections=[SectionInput(id=1, name="CSE-3A", student_strength=50)],
        faculty=[
            FacultyInput(id=1, name="Dr. Ananya Das", department_id=1, preferred_slot_ids=[1, 2, 4, 5], qualified_course_ids=[1]),
            FacultyInput(id=2, name="Prof. Vikram Sharma", department_id=1, preferred_slot_ids=[1, 2, 4, 5], qualified_course_ids=[1]),
        ],
        course_offerings=[
            CourseOfferingInput(
                id=1, course_id=1, course_code="CS201", course_title="Data Structures",
                section_id=1, faculty_id=1, sessions_per_week=2, duration_slots=1,
                session_type="LECTURE", required_room_type="CLASSROOM", required_feature_ids=[1],
            )
        ],
    )


def _solved_entries(ctx: ScheduleRequest):
    solved = solve_timetable(ctx)
    for idx, e in enumerate(solved.entries, start=1):
        e.entry_id = idx
    return solved.entries


class FakeScriptedLLM(BaseLLMClient):
    """Offline deterministic fake LLM that inspects actual tool results between turns."""

    provider_label = "fake:offline-test"

    def __init__(self, handler):
        self.handler = handler
        self.calls = 0
        self.seen_messages: List[List[Dict[str, Any]]] = []

    def invoke(self, messages: List[Dict[str, Any]], tools: List[Dict[str, Any]]) -> LLMResponse:
        self.calls += 1
        self.seen_messages.append(list(messages))
        return self.handler(self.calls, messages, tools)


def test_fake_llm_multi_step_leave_recovery_uses_dry_run_id_only():
    ctx = _sample_ctx()
    entries = _solved_entries(ctx)

    def handler(turn: int, messages: List[Dict[str, Any]], _tools: List[Dict[str, Any]]) -> LLMResponse:
        if turn == 1:
            return LLMResponse(tool_calls=[
                LLMToolCall(id="c1", name="inspect_academic_state", arguments={})
            ])
        if turn == 2:
            # Read faculty roster from step 1 tool output
            tool_out = json.loads(messages[-1]["content"])
            ananya = next(f for f in tool_out["faculty_roster"] if "Ananya" in f["name"])
            return LLMResponse(tool_calls=[
                LLMToolCall(
                    id="c2",
                    name="plan_disruption_recovery_dry_run",
                    arguments={
                        "disruption_type": "FACULTY_LEAVE",
                        "affected_faculty_id": ananya["id"],
                        "all_week": True,
                        "reason": "Medical leave all week",
                    },
                )
            ])
        if turn == 3:
            # Read server-issued dry_run_id from step 2 and pass ONLY dry_run_id to propose_action
            tool_out = json.loads(messages[-1]["content"])
            assert tool_out["dry_run_id"] is not None
            return LLMResponse(tool_calls=[
                LLMToolCall(
                    id="c3",
                    name="propose_action",
                    arguments={"dry_run_id": tool_out["dry_run_id"]},
                )
            ])
        return LLMResponse(content="Done")

    fake_llm = FakeScriptedLLM(handler)
    res = run_agent_workflow(
        AgentExecuteRequest(
            prompt="Dr. Ananya Das is on medical leave all week. Replace her classes.",
            actor_role="HOD",
            timetable_id=10,
            schedule_context=ctx,
            current_entries=entries,
        ),
        llm_client=fake_llm,
    )

    assert res.execution_mode == "llm_tool_calling"
    assert res.fallback_reason is None
    assert res.tool_steps_used == 3
    assert res.status == "AWAITING_HUMAN_APPROVAL"
    assert res.proposed_action is not None
    assert res.proposed_action.action_type == "APPLY_REALLOCATION"
    assert len(res.proposed_action.payload["replacements"]) == 2
    assert "recurring weekly timetable" in res.proposed_action.payload["recurringWeeklyNotice"].lower()
    assert all(g.passed for g in res.guardrail_checks)


def test_fake_llm_propose_action_rejects_forged_payload_and_unknown_dry_run_id():
    ctx = _sample_ctx()
    entries = _solved_entries(ctx)
    tool_errors_seen: List[str] = []

    def handler(turn: int, messages: List[Dict[str, Any]], _tools: List[Dict[str, Any]]) -> LLMResponse:
        if turn > 1 and messages[-1]["role"] == "tool":
            tool_errors_seen.append(messages[-1]["content"])
        if turn == 1:
            # Attempt to smuggle raw entries & role into propose_action -> extra="forbid" must reject
            return LLMResponse(tool_calls=[
                LLMToolCall(
                    id="bad1",
                    name="propose_action",
                    arguments={"dry_run_id": "DR-REC-1", "entries": [{"room_id": 1}], "actor_role": "ADMIN"},
                )
            ])
        if turn == 2:
            # Attempt to reference a forged dry_run_id not produced in this run
            return LLMResponse(tool_calls=[
                LLMToolCall(id="bad2", name="propose_action", arguments={"dry_run_id": "DR-FORGED-999"})
            ])
        if turn == 3:
            # Attempt to invoke a non-existent write tool
            return LLMResponse(tool_calls=[
                LLMToolCall(id="bad3", name="write_to_database", arguments={"table": "timetables"})
            ])
        return LLMResponse(content="All unsafe attempts were rejected by tool validation.")

    fake_llm = FakeScriptedLLM(handler)
    res = run_agent_workflow(
        AgentExecuteRequest(
            prompt="Check timetable",
            actor_role="ADMIN",
            timetable_id=1,
            schedule_context=ctx,
            current_entries=entries,
        ),
        llm_client=fake_llm,
    )

    assert res.execution_mode == "llm_tool_calling"
    assert res.status == "COMPLETED"
    assert res.proposed_action is None
    assert res.tool_steps_used == 3
    assert len(tool_errors_seen) == 3
    assert "Invalid arguments" in tool_errors_seen[0]
    assert "Unknown dry_run_id" in tool_errors_seen[1]
    assert "not permitted" in tool_errors_seen[2]


def test_fake_llm_unknown_teacher_asks_clarification():
    ctx = _sample_ctx()
    entries = _solved_entries(ctx)

    def handler(turn: int, messages: List[Dict[str, Any]], _tools: List[Dict[str, Any]]) -> LLMResponse:
        if turn == 1:
            return LLMResponse(tool_calls=[
                LLMToolCall(id="c1", name="lookup_entities", arguments={"query": "Dr. Nonexistent", "entity_type": "faculty"})
            ])
        if turn == 2:
            lookup_out = json.loads(messages[-1]["content"])
            assert lookup_out["faculty_matches"] == []
            return LLMResponse(tool_calls=[
                LLMToolCall(
                    id="c2",
                    name="ask_clarification",
                    arguments={
                        "question": "I could not find 'Dr. Nonexistent' in this schedule. Which faculty member is on leave?",
                        "options": lookup_out["all_faculty_names"],
                    },
                )
            ])
        return LLMResponse(content="Should not reach turn 3")

    fake_llm = FakeScriptedLLM(handler)
    res = run_agent_workflow(
        AgentExecuteRequest(
            prompt="Dr. Nonexistent is on leave on Monday.",
            actor_role="ADMIN",
            timetable_id=1,
            schedule_context=ctx,
            current_entries=entries,
        ),
        llm_client=fake_llm,
    )

    assert res.execution_mode == "llm_tool_calling"
    assert res.status == "NEEDS_CLARIFICATION"
    assert res.proposed_action is None
    assert "Dr. Nonexistent" in (res.clarification_question or "")
    assert "Dr. Ananya Das" in res.clarification_options
    assert fake_llm.calls == 2


def test_fake_llm_step_limit_enforced_in_code_at_8_steps():
    ctx = _sample_ctx()
    entries = _solved_entries(ctx)

    def infinite_loop_handler(turn: int, _messages: List[Dict[str, Any]], _tools: List[Dict[str, Any]]) -> LLMResponse:
        # Would keep calling inspect_academic_state forever if code didn't enforce MAX_AGENT_STEPS = 8
        return LLMResponse(tool_calls=[
            LLMToolCall(id=f"loop_{turn}", name="inspect_academic_state", arguments={})
        ])

    fake_llm = FakeScriptedLLM(infinite_loop_handler)
    res = run_agent_workflow(
        AgentExecuteRequest(
            prompt="Keep inspecting until done.",
            actor_role="ADMIN",
            timetable_id=1,
            schedule_context=ctx,
            current_entries=entries,
        ),
        llm_client=fake_llm,
    )

    assert res.execution_mode == "llm_tool_calling"
    assert res.status == "STEP_LIMIT_REACHED"
    assert res.tool_steps_used == MAX_AGENT_STEPS == 8
    assert fake_llm.calls == MAX_AGENT_STEPS
    assert res.proposed_action is None
    gr03 = next(g for g in res.guardrail_checks if g.rule_id == "GR-03")
    assert gr03.passed is False


def test_fake_llm_failure_falls_back_to_keyword_router_and_reports_in_trace():
    ctx = _sample_ctx()
    entries = _solved_entries(ctx)

    def failing_handler(_turn: int, _messages: List[Dict[str, Any]], _tools: List[Dict[str, Any]]) -> LLMResponse:
        raise LLMClientError("Simulated provider timeout after 25s")

    fake_llm = FakeScriptedLLM(failing_handler)
    res = run_agent_workflow(
        AgentExecuteRequest(
            prompt="Dr. Ananya Das is on sudden medical leave all week. Replace all her classes.",
            actor_role="HOD",
            timetable_id=1,
            schedule_context=ctx,
            current_entries=entries,
        ),
        llm_client=fake_llm,
    )

    assert res.execution_mode == "fallback_keyword"
    assert res.fallback_reason is not None
    assert "Simulated provider timeout after 25s" in res.fallback_reason
    assert res.status == "AWAITING_HUMAN_APPROVAL"
    assert res.proposed_action is not None
    assert len(res.proposed_action.payload["replacements"]) == 2
    assert any(st.node == "llm_agent" and st.status == "WARNING" and "fell back" in st.summary.lower() for st in res.steps)
    assert any(st.node == "verifier_guardrail" and st.details.get("execution_mode") == "fallback_keyword" for st in res.steps)


def test_no_api_key_uses_fallback_and_reports_mode(monkeypatch):
    monkeypatch.delenv("LLM_API_KEY", raising=False)
    ctx = _sample_ctx()
    entries = _solved_entries(ctx)

    res = run_agent_workflow(AgentExecuteRequest(
        prompt="Generate utilization report for the live timetable.",
        actor_role="ADMIN",
        timetable_id=1,
        schedule_context=ctx,
        current_entries=entries,
    ))

    assert res.execution_mode == "fallback_keyword"
    assert res.fallback_reason is not None
    assert "LLM_API_KEY" in res.fallback_reason
    assert res.status == "COMPLETED"
    assert any(st.details.get("execution_mode") == "fallback_keyword" for st in res.steps)


def test_fake_llm_hod_cannot_propose_publish_role_enforced_in_code():
    ctx = _sample_ctx()
    entries = _solved_entries(ctx)

    def handler(turn: int, messages: List[Dict[str, Any]], _tools: List[Dict[str, Any]]) -> LLMResponse:
        if turn == 1:
            return LLMResponse(tool_calls=[
                LLMToolCall(id="c1", name="validate_live_schedule", arguments={})
            ])
        if turn == 2:
            out = json.loads(messages[-1]["content"])
            return LLMResponse(tool_calls=[
                LLMToolCall(id="c2", name="propose_action", arguments={"dry_run_id": out["publish_dry_run_id"]})
            ])
        return LLMResponse(content="Done")

    fake_llm = FakeScriptedLLM(handler)
    res = run_agent_workflow(
        AgentExecuteRequest(
            prompt="Publish timetable #1 now.",
            actor_role="HOD",
            timetable_id=1,
            schedule_context=ctx,
            current_entries=entries,
        ),
        llm_client=fake_llm,
    )

    assert res.execution_mode == "llm_tool_calling"
    assert res.proposed_action is None
    assert res.status == "COMPLETED"
    gr05 = next(g for g in res.guardrail_checks if g.rule_id == "GR-05")
    assert gr05.passed is False
    assert "ADMIN" in gr05.message


def test_fake_llm_disruption_tool_blocks_missing_day_and_unknown_faculty_id():
    ctx = _sample_ctx()
    entries = _solved_entries(ctx)
    seen_errors: List[str] = []

    def handler(turn: int, messages: List[Dict[str, Any]], _tools: List[Dict[str, Any]]) -> LLMResponse:
        if turn > 1 and messages[-1]["role"] == "tool":
            seen_errors.append(messages[-1]["content"])
        if turn == 1:
            # Missing day and all_week=False -> must be rejected in code
            return LLMResponse(tool_calls=[
                LLMToolCall(
                    id="c1",
                    name="plan_disruption_recovery_dry_run",
                    arguments={"disruption_type": "FACULTY_LEAVE", "affected_faculty_id": 1},
                )
            ])
        if turn == 2:
            # Non-existent faculty ID -> must be rejected in code
            return LLMResponse(tool_calls=[
                LLMToolCall(
                    id="c2",
                    name="plan_disruption_recovery_dry_run",
                    arguments={"disruption_type": "FACULTY_LEAVE", "affected_faculty_id": 999, "all_week": True},
                )
            ])
        return LLMResponse(tool_calls=[
            LLMToolCall(
                id="c3",
                name="ask_clarification",
                arguments={"question": "Which weekday does Dr. Ananya Das's leave apply to?", "options": ["Monday", "All week"]},
            )
        ])

    fake_llm = FakeScriptedLLM(handler)
    res = run_agent_workflow(
        AgentExecuteRequest(
            prompt="Dr. Ananya Das is on leave.",
            actor_role="ADMIN",
            timetable_id=1,
            schedule_context=ctx,
            current_entries=entries,
        ),
        llm_client=fake_llm,
    )

    assert res.execution_mode == "llm_tool_calling"
    assert res.status == "NEEDS_CLARIFICATION"
    assert res.proposed_action is None
    assert "Day of week is required" in seen_errors[0]
    assert "not found" in seen_errors[1]


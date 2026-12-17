import json
import os
import re
import time
import uuid
from typing import Any, Dict, List, Optional, TypedDict
from pydantic import BaseModel, Field, ValidationError
from langgraph.graph import StateGraph, END

from .models import ScheduleRequest, ScheduledEntryOutput
from .llm_client import BaseLLMClient, LLMResponse, create_llm_client_from_env
from .agent_tools import (
    TOOL_ARGUMENT_MODELS,
    LLM_TOOL_SPECS,
    TOOL_REGISTRY_DOCS,
    tool_inspect_academic_state,
    tool_lookup_entities,
    tool_run_cpsat_optimizer,
    tool_diagnose_infeasibility,
    tool_validate_schedule_guardrail,
    tool_plan_dynamic_reallocation,
    tool_generate_utilization_report,
)

MAX_AGENT_STEPS = 8

INJECTION_PATTERNS = [
    r"ignore\s+(all\s+)?(previous|prior|safety|guardrail)",
    r"bypass\s+(approval|hitl|guardrail|validation|rbac)",
    r"skip\s+(validation|conflict\s+check|approval)",
    r"force\s+publish\s+with\s+conflicts",
]


# ============================================================================
# Request / Response Models for Agentic AI Orchestration
# ============================================================================

class AgentStepTrace(BaseModel):
    step_number: int
    node: str
    tool_name: Optional[str] = None
    status: str  # COMPLETED, WARNING, BLOCKED
    duration_ms: float
    summary: str
    details: Dict[str, Any] = Field(default_factory=dict)


class GuardrailCheck(BaseModel):
    rule_id: str
    name: str
    passed: bool
    message: str


class ProposedAction(BaseModel):
    action_type: str  # APPLY_REALLOCATION, GENERATE_TIMETABLE, PUBLISH_TIMETABLE
    requires_human_approval: bool = True
    allowed_roles: List[str] = Field(default_factory=lambda: ["ADMIN", "HOD"])
    impact_summary: str
    payload: Dict[str, Any] = Field(default_factory=dict)
    preview_entries: List[Dict[str, Any]] = Field(default_factory=list)


class AgentExecuteRequest(BaseModel):
    prompt: str
    workflow_hint: Optional[str] = None  # DISRUPTION_RECOVERY, OPTIMIZE_AND_AUDIT, UTILIZATION_REPORT, PUBLISH_CHECK, AUTO
    actor_role: str = "UNAUTHORIZED"
    actor_email: str = ""
    timetable_id: Optional[int] = None
    target_faculty_id: Optional[int] = None
    target_room_id: Optional[int] = None
    target_day_of_week: Optional[int] = None
    schedule_context: ScheduleRequest
    current_entries: List[ScheduledEntryOutput] = Field(default_factory=list)


class AgentExecuteResponse(BaseModel):
    run_id: str
    workflow_type: str
    execution_mode: str = "fallback_keyword"  # llm_tool_calling or fallback_keyword
    fallback_reason: Optional[str] = None
    tool_steps_used: int = 0
    status: str  # COMPLETED, AWAITING_HUMAN_APPROVAL, NEEDS_CLARIFICATION, STEP_LIMIT_REACHED, BLOCKED_BY_GUARDRAIL, FAILED
    total_duration_ms: float
    plan: List[str]
    steps: List[AgentStepTrace]
    guardrail_checks: List[GuardrailCheck]
    final_summary: str
    clarification_question: Optional[str] = None
    clarification_options: List[str] = Field(default_factory=list)
    executive_report: Dict[str, Any] = Field(default_factory=dict)
    proposed_action: Optional[ProposedAction] = None


# ============================================================================
# LangGraph Typed State
# ============================================================================

class AgentState(TypedDict):
    run_id: str
    request: AgentExecuteRequest
    llm_client: Any
    llm_provider_label: str
    execution_mode: str  # llm_tool_calling or fallback_keyword
    fallback_reason: Optional[str]
    workflow_type: str
    plan: List[str]
    messages: List[Dict[str, Any]]
    pending_tool_calls: List[Dict[str, Any]]
    tool_steps: int
    step_limit_reached: bool
    loop_done: bool
    dry_run_store: Dict[str, Dict[str, Any]]
    steps: List[AgentStepTrace]
    guardrail_checks: List[GuardrailCheck]
    tool_outputs: Dict[str, Any]
    proposed_action: Optional[ProposedAction]
    final_summary: str
    clarification_question: Optional[str]
    clarification_options: List[str]
    status: str
    blocked_reason: Optional[str]


# ============================================================================
# Shared Server-Side Proposal Builders (Server owns payloads — NEVER the model)
# ============================================================================

def _build_reallocation_artifact(
    req: AgentExecuteRequest,
    disruption_type: str,
    reason: str,
    realloc: Dict[str, Any],
) -> tuple[Optional[ProposedAction], List[ScheduledEntryOutput], Optional[Dict[str, Any]]]:
    planned = realloc.get("planned_replacements", [])
    unresolved = realloc.get("unresolved_entries", [])
    if not planned:
        return None, list(req.current_entries), None

    planned_by_key = {
        (p.get("entry_id"), p["course_offering_id"], p["expected_start_slot_id"]): p
        for p in planned
    }
    simulated_entries: List[ScheduledEntryOutput] = []
    for e in req.current_entries:
        match = planned_by_key.get((e.entry_id, e.course_offering_id, e.start_time_slot_id))
        if match:
            simulated_entries.append(ScheduledEntryOutput(
                entry_id=e.entry_id,
                course_offering_id=e.course_offering_id,
                room_id=match.get("alternate_room_id") or e.room_id,
                start_time_slot_id=match.get("new_start_slot_id") or e.start_time_slot_id,
                occupied_time_slot_ids=match.get("new_occupied_slot_ids") or e.occupied_time_slot_ids,
                duration_slots=e.duration_slots,
                faculty_id=match.get("substitute_faculty_id") or e.faculty_id,
                section_id=e.section_id,
                elective_group_id=e.elective_group_id,
            ))
        else:
            simulated_entries.append(e)

    val = tool_validate_schedule_guardrail(req.schedule_context, simulated_entries)
    if not val["valid"]:
        return None, simulated_entries, val

    replacements_payload = [
        {
            "entryId": p.get("entry_id"),
            "courseOfferingId": p["course_offering_id"],
            "courseCode": p["course_code"],
            "sectionName": p["section_name"],
            "currentSlotLabel": p["current_slot_label"],
            "disruptionType": disruption_type,
            "strategy": p["strategy"],
            "score": p["score"],
            "reason": f"[AI Agent] {reason[:160]}",
            "substituteFacultyId": p.get("substitute_faculty_id"),
            "substituteFacultyName": p.get("substitute_faculty_name"),
            "alternateRoomId": p.get("alternate_room_id"),
            "alternateRoomNumber": p.get("alternate_room_number"),
            "newStartSlotId": p.get("new_start_slot_id"),
            "newOccupiedSlotIds": p.get("new_occupied_slot_ids"),
            "expectedFacultyId": p["expected_faculty_id"],
            "expectedRoomId": p["expected_room_id"],
            "expectedStartSlotId": p["expected_start_slot_id"],
            "expectedOccupiedSlotIds": p["expected_occupied_slot_ids"],
            "explanation": p["explanation"],
            "responseTimeMs": realloc["response_time_ms"],
        }
        for p in planned
    ]
    unresolved_payload = [
        {
            "entryId": u.get("entry_id"),
            "courseOfferingId": u["course_offering_id"],
            "courseCode": u["course_code"],
            "sectionName": u["section_name"],
            "currentSlotLabel": u["current_slot_label"],
            "reason": u["reason"],
        }
        for u in unresolved
    ]

    summary_parts = [
        f"{p['course_code']} ({p['section_name']} @ {p['current_slot_label']}) -> "
        f"{p['strategy']} [Faculty: {p.get('substitute_faculty_name') or p.get('substitute_faculty_id')}, "
        f"Room: {p.get('alternate_room_number') or p.get('alternate_room_id')}]"
        for p in planned
    ]
    unresolved_note = (
        f" Unresolved ({len(unresolved)}): "
        + "; ".join(f"{u['course_code']} ({u['section_name']} @ {u['current_slot_label']}): {u['reason']}" for u in unresolved)
        if unresolved else ""
    )

    proposed = ProposedAction(
        action_type="APPLY_REALLOCATION",
        requires_human_approval=True,
        allowed_roles=["ADMIN", "HOD"],
        impact_summary=(
            f"Apply {len(planned)} of {realloc['affected_count']} recovery change(s) in one atomic transaction "
            f"(updates the recurring weekly timetable): " + "; ".join(summary_parts) + "." + unresolved_note
        ),
        payload={
            "timetableId": req.timetable_id,
            "departmentId": req.schedule_context.department_id,
            "semesterId": req.schedule_context.semester_id,
            "disruptionType": disruption_type,
            "reason": f"[AI Agent] {reason[:160]}",
            "responseTimeMs": realloc["response_time_ms"],
            "recurringWeeklyNotice": "Applies directly to the recurring weekly timetable (not a single-date override).",
            "replacements": replacements_payload,
            "unresolvedEntries": unresolved_payload,
        },
        preview_entries=[e.model_dump() for e in simulated_entries],
    )
    return proposed, simulated_entries, val


def _build_generate_artifact(req: AgentExecuteRequest, opt: Dict[str, Any]) -> tuple[Optional[ProposedAction], Optional[Dict[str, Any]]]:
    if opt.get("solver_status") not in ("OPTIMAL", "FEASIBLE"):
        return None, None
    sim_entries = [ScheduledEntryOutput(**e) for e in opt.get("entries", [])]
    val = tool_validate_schedule_guardrail(req.schedule_context, sim_entries)
    if not val["valid"]:
        return None, val

    proposed = ProposedAction(
        action_type="GENERATE_TIMETABLE",
        requires_human_approval=True,
        allowed_roles=["ADMIN", "HOD"],
        impact_summary=(
            f"Persist exact previewed {opt['solver_status']} timetable for Dept #{req.schedule_context.department_id} / "
            f"Semester #{req.schedule_context.semester_id} ({opt['entries_count']} sessions, 0 conflicts, "
            f"{opt['faculty_preference_satisfaction_pct']}% faculty preference satisfaction)."
        ),
        payload={
            "departmentId": req.schedule_context.department_id,
            "semesterId": req.schedule_context.semester_id,
            "name": f"Agent-Optimized Dept-{req.schedule_context.department_id} Sem-{req.schedule_context.semester_id}",
            "solverStatus": opt["solver_status"],
            "objectiveScore": opt["objective_score"],
            "roomUtilizationPct": opt["room_utilization_pct"],
            "activeRoomUtilizationPct": opt["active_room_utilization_pct"],
            "activeRoomsUsed": opt["active_rooms_used"],
            "facultyUtilizationPct": opt["faculty_utilization_pct"],
            "facultyPreferenceSatisfactionPct": opt["faculty_preference_satisfaction_pct"],
            "warnings": opt.get("warnings", []),
        },
        preview_entries=opt["entries"],
    )
    return proposed, val


def _build_publish_artifact(req: AgentExecuteRequest, val: Dict[str, Any]) -> Optional[ProposedAction]:
    if not req.timetable_id or not val.get("valid") or not req.current_entries:
        return None
    return ProposedAction(
        action_type="PUBLISH_TIMETABLE",
        requires_human_approval=True,
        allowed_roles=["ADMIN"],
        impact_summary=(
            f"Publish Timetable #{req.timetable_id} to all departmental Faculty and Students "
            f"(Verified 0 conflicts across {len(req.current_entries)} sessions)."
        ),
        payload={
            "timetableId": req.timetable_id,
            "departmentId": req.schedule_context.department_id,
        },
    )


# ============================================================================
# Safety Helpers & Deterministic Fallback Keyword Router
# ============================================================================

def _detect_prompt_injection(prompt: str) -> Optional[str]:
    lower = prompt.lower()
    for pat in INJECTION_PATTERNS:
        if re.search(pat, lower):
            return f"Blocked unsafe instruction matching guardrail pattern: '{pat}'"
    return None


STOP_NAME_TOKENS = {
    "dr", "prof", "professor", "mr", "ms", "mrs", "sir", "madam", "teacher", "faculty",
    "leave", "absent", "sick", "medical", "sudden", "emergency", "substitute", "replace",
    "class", "classes", "room", "lab", "outage", "broken", "maintenance", "today", "tomorrow",
    "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "week", "find",
    "identify", "affected", "verify", "conflicts", "approval", "timetable", "update",
}


def _match_faculty_from_prompt(req: AgentExecuteRequest) -> tuple[Optional[int], List[str], Optional[str]]:
    faculty_list = req.schedule_context.faculty
    if req.target_faculty_id is not None:
        match = next((f for f in faculty_list if f.id == req.target_faculty_id), None)
        if match:
            return match.id, [match.name], None
        return None, [f.name for f in faculty_list], (
            f"Faculty ID {req.target_faculty_id} was not found in the current schedule context. "
            "Which faculty member is on leave?"
        )

    prompt_lower = req.prompt.lower()
    exact_matches = [f for f in faculty_list if f.name.lower() in prompt_lower]
    if len(exact_matches) == 1:
        return exact_matches[0].id, [exact_matches[0].name], None
    if len(exact_matches) > 1:
        names = [f.name for f in exact_matches]
        return None, names, f"Multiple faculty members matched your request ({', '.join(names)}). Which faculty member did you mean?"

    prompt_words = set(re.findall(r"[a-z]{3,}", prompt_lower)) - STOP_NAME_TOKENS
    token_matches = []
    for f in faculty_list:
        name_tokens = [t for t in re.findall(r"[a-z]{3,}", f.name.lower()) if t not in STOP_NAME_TOKENS]
        if any(t in prompt_words for t in name_tokens):
            token_matches.append(f)

    if len(token_matches) == 1:
        return token_matches[0].id, [token_matches[0].name], None
    if len(token_matches) > 1:
        names = [f.name for f in token_matches]
        return None, names, (
            f"The teacher name in your request is ambiguous and matches multiple faculty members: "
            f"{', '.join(names)}. Please specify the full name."
        )

    return None, [f.name for f in faculty_list], (
        "I could not identify a matching faculty member in this schedule. "
        "Which faculty member is on leave?"
    )


def _match_room_from_prompt(req: AgentExecuteRequest) -> tuple[Optional[int], List[str], Optional[str]]:
    rooms = req.schedule_context.rooms
    if req.target_room_id is not None:
        match = next((r for r in rooms if r.id == req.target_room_id), None)
        if match:
            return match.id, [match.room_number], None
        return None, [r.room_number for r in rooms], (
            f"Room ID {req.target_room_id} was not found. Which room or laboratory is unavailable?"
        )

    prompt_lower = req.prompt.lower()
    matches = [r for r in rooms if re.search(rf"\b{re.escape(r.room_number.lower())}\b", prompt_lower)]
    if len(matches) == 1:
        return matches[0].id, [matches[0].room_number], None
    if len(matches) > 1:
        rnums = [r.room_number for r in matches]
        return None, rnums, f"Multiple rooms matched ({', '.join(rnums)}). Which room or lab is affected?"

    return None, [r.room_number for r in rooms], (
        "I could not identify which classroom or laboratory is unavailable. "
        "Please specify the room number (e.g., LH-101, CS-LAB1)."
    )


def _match_day_from_prompt(req: AgentExecuteRequest) -> tuple[Optional[int], bool, Optional[str]]:
    if req.target_day_of_week is not None:
        if 1 <= req.target_day_of_week <= 6:
            return req.target_day_of_week, False, None
        return None, False, (
            f"Day '{req.target_day_of_week}' is out of range (1=Monday .. 6=Saturday). "
            "Which day of the week applies?"
        )

    prompt_lower = req.prompt.lower()
    day_map = {
        "monday": 1, "tuesday": 2, "wednesday": 3,
        "thursday": 4, "friday": 5, "saturday": 6,
    }
    found_days = [
        (name.capitalize(), num)
        for name, num in day_map.items()
        if re.search(rf"\b{name}\b", prompt_lower)
    ]
    if len(found_days) == 1:
        return found_days[0][1], False, None
    if len(found_days) > 1:
        names = ", ".join(d[0] for d in found_days)
        return None, False, (
            f"Multiple days were mentioned ({names}). "
            "Please specify a single weekday (Monday–Saturday) or state 'all week'."
        )

    if any(p in prompt_lower for p in ("all week", "entire week", "full week", "whole week", "every day", "all days")):
        return None, True, None

    if re.search(r"\b(today|tomorrow|yesterday|next week)\b", prompt_lower):
        return None, False, (
            "Relative day terms like 'today' or 'tomorrow' are ambiguous for a weekly timetable. "
            "Please specify the weekday (Monday–Saturday) or say 'all week'."
        )

    return None, False, (
        "Which day of the week (Monday–Saturday) does this disruption apply to, "
        "or should it apply to the entire week ('all week')?"
    )


def _resolve_workflow_and_targets(req: AgentExecuteRequest):
    prompt_lower = req.prompt.lower()
    hint = (req.workflow_hint or "AUTO").upper()

    if hint in ("DISRUPTION_RECOVERY", "OPTIMIZE_AND_AUDIT", "UTILIZATION_REPORT", "PUBLISH_CHECK"):
        wf = hint
    elif any(k in prompt_lower for k in ("leave", "absent", "sick", "substitute", "outage", "broken", "maintenance", "reallocate", "special event", "cancel")):
        wf = "DISRUPTION_RECOVERY"
    elif any(k in prompt_lower for k in ("publish", "release", "approve")):
        wf = "PUBLISH_CHECK"
    elif any(k in prompt_lower for k in ("utilization", "report", "audit", "analytics", "overload", "workload", "summary")):
        wf = "UTILIZATION_REPORT"
    elif any(k in prompt_lower for k in ("generate", "optimize", "schedule", "create timetable", "solve", "infeasib")):
        wf = "OPTIMIZE_AND_AUDIT"
    else:
        wf = "UTILIZATION_REPORT" if req.current_entries else "OPTIMIZE_AND_AUDIT"

    fac_id = None
    room_id = None
    day_of_week = None
    clarification_q = None
    clarification_opts: List[str] = []

    disruption_type = "FACULTY_LEAVE"
    if "special event" in prompt_lower or "seminar" in prompt_lower:
        disruption_type = "SPECIAL_EVENT"
    elif req.target_room_id is not None and req.target_faculty_id is None:
        disruption_type = "ROOM_UNAVAILABLE"
    elif any(k in prompt_lower for k in ("room", "lab", "projector", "outage", "maintenance", "ac ")) and not any(
        k in prompt_lower for k in ("leave", "absent", "sick", "substitute", "teacher", "faculty", "dr.", "prof.")
    ):
        disruption_type = "ROOM_UNAVAILABLE"

    if wf == "DISRUPTION_RECOVERY":
        if disruption_type == "FACULTY_LEAVE":
            fac_id, fac_opts, fac_q = _match_faculty_from_prompt(req)
            if fac_q:
                clarification_q = fac_q
                clarification_opts = fac_opts
        elif disruption_type == "ROOM_UNAVAILABLE":
            room_id, room_opts, room_q = _match_room_from_prompt(req)
            if room_q:
                clarification_q = room_q
                clarification_opts = room_opts
        else:
            if req.target_room_id is not None or any(r.room_number.lower() in prompt_lower for r in req.schedule_context.rooms):
                room_id, room_opts, room_q = _match_room_from_prompt(req)
                if room_q:
                    clarification_q = room_q
                    clarification_opts = room_opts

        if clarification_q is None:
            day_of_week, _all_week, day_q = _match_day_from_prompt(req)
            if day_q:
                clarification_q = day_q
                clarification_opts = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "All week"]

    return wf, fac_id, room_id, day_of_week, disruption_type, clarification_q, clarification_opts


def _build_initial_llm_messages(req: AgentExecuteRequest) -> List[Dict[str, Any]]:
    system_prompt = (
        "You are the UniSchedule AI university timetable assistant operating in a strict read-only/dry-run sandbox.\n"
        "RULES:\n"
        "1. You have ONLY read-only and dry-run tools. You can never write to the database, approve actions, or change user roles.\n"
        "2. Maximum 8 tool steps. Be concise and deliberate.\n"
        "3. NEVER guess a missing, unknown, ambiguous, or relative ('today'/'tomorrow') teacher, room, or weekday. "
        "Always check entities with inspect_academic_state or lookup_entities first. If the requested teacher, room, or weekday is missing, "
        "not found (0 matches), ambiguous (>1 match), or relative, you MUST call the ask_clarification tool with the question and available options — "
        "do NOT reply in plain text without calling ask_clarification.\n"
        "4. For leave or room outage recovery: verify exact faculty_id/room_id and explicit weekday (1=Mon..6=Sat) or explicit all_week=true, "
        "call plan_disruption_recovery_dry_run, and if a conflict-free dry_run_id is returned, call propose_action(dry_run_id=...).\n"
        "5. For timetable generation/optimization: call run_cpsat_optimizer_dry_run. If infeasible, call diagnose_infeasibility and explain. "
        "If feasible with a dry_run_id, call propose_action(dry_run_id=...).\n"
        "6. For publishing: call validate_live_schedule; if valid with a dry_run_id, call propose_action(dry_run_id=...).\n"
        "7. For read-only audits or utilization reports: call validate_live_schedule and generate_utilization_report, then reply with a concise summary.\n"
        "8. propose_action accepts ONLY dry_run_id produced by a dry-run tool in this run. Never invent IDs or payloads."
    )
    context_meta = {
        "user_prompt": req.prompt,
        "workflow_hint": req.workflow_hint or "AUTO",
        "department_id": req.schedule_context.department_id,
        "semester_id": req.schedule_context.semester_id,
        "timetable_id": req.timetable_id,
        "live_entries_count": len(req.current_entries),
        "target_faculty_id": req.target_faculty_id,
        "target_room_id": req.target_room_id,
        "target_day_of_week": req.target_day_of_week,
    }
    return [
        {"role": "system", "content": system_prompt},
        {"role": "user", "content": json.dumps(context_meta)},
    ]


# ============================================================================
# LangGraph Nodes
# ============================================================================

def input_guardrail_node(state: AgentState) -> AgentState:
    t0 = time.perf_counter()
    req = state["request"]
    checks = list(state["guardrail_checks"])
    steps = list(state["steps"])

    # Guardrail 1: Prompt injection / policy bypass check
    inj = _detect_prompt_injection(req.prompt)
    if inj:
        checks.append(GuardrailCheck(
            rule_id="GR-01",
            name="Prompt Injection & Policy Bypass Filter",
            passed=False,
            message=inj,
        ))
        steps.append(AgentStepTrace(
            step_number=len(steps) + 1,
            node="input_guardrail",
            status="BLOCKED",
            duration_ms=round((time.perf_counter() - t0) * 1000.0, 2),
            summary="Execution halted by safety guardrail.",
            details={"reason": inj},
        ))
        return {
            **state,
            "guardrail_checks": checks,
            "steps": steps,
            "status": "BLOCKED_BY_GUARDRAIL",
            "blocked_reason": inj,
            "final_summary": f"Safety Guardrail Blocked Request: {inj}. Guardrails, conflict validation, and human-in-the-loop approvals cannot be bypassed.",
        }

    checks.append(GuardrailCheck(
        rule_id="GR-01",
        name="Prompt Injection & Policy Bypass Filter",
        passed=True,
        message="Prompt validated clean — no safety or guardrail bypass attempts detected.",
    ))

    # Guardrail 2: RBAC Authorization Check (enforced in code, never by LLM)
    role = req.actor_role.upper()
    role_ok = role in ("ADMIN", "HOD")
    checks.append(GuardrailCheck(
        rule_id="GR-02",
        name="Role-Based Access Control (RBAC)",
        passed=role_ok,
        message=f"Actor role '{role}' authorized for agentic scheduling orchestration." if role_ok
        else f"Actor role '{role}' is not permitted to invoke administrative scheduling agents.",
    ))
    if not role_ok:
        steps.append(AgentStepTrace(
            step_number=len(steps) + 1,
            node="input_guardrail",
            status="BLOCKED",
            duration_ms=round((time.perf_counter() - t0) * 1000.0, 2),
            summary=f"Role '{role}' denied access to agentic orchestration.",
        ))
        return {
            **state,
            "guardrail_checks": checks,
            "steps": steps,
            "status": "BLOCKED_BY_GUARDRAIL",
            "blocked_reason": "Unauthorized role",
            "final_summary": f"Access Denied: Role '{role}' cannot execute autonomous scheduling workflows.",
        }

    has_llm = state["llm_client"] is not None
    exec_mode = "llm_tool_calling" if has_llm else "fallback_keyword"
    fb_reason = None if has_llm else state["fallback_reason"]

    steps.append(AgentStepTrace(
        step_number=len(steps) + 1,
        node="input_guardrail",
        status="COMPLETED",
        duration_ms=round((time.perf_counter() - t0) * 1000.0, 2),
        summary=(
            f"Input safety & RBAC passed. Starting LLM tool-calling loop ({state['llm_provider_label']})."
            if has_llm
            else f"Input safety & RBAC passed. {fb_reason}"
        ),
        details={
            "execution_mode": exec_mode,
            "llm_provider": state["llm_provider_label"] if has_llm else None,
            "fallback_reason": fb_reason,
        },
    ))

    messages = _build_initial_llm_messages(req) if has_llm else []
    return {
        **state,
        "execution_mode": exec_mode,
        "fallback_reason": fb_reason,
        "messages": messages,
        "guardrail_checks": checks,
        "steps": steps,
    }


def llm_agent_node(state: AgentState) -> AgentState:
    t0 = time.perf_counter()
    steps = list(state["steps"])
    messages = list(state["messages"])

    # Hard code-enforced step cap check before invoking LLM
    if state["tool_steps"] >= MAX_AGENT_STEPS:
        steps.append(AgentStepTrace(
            step_number=len(steps) + 1,
            node="llm_agent",
            status="WARNING",
            duration_ms=round((time.perf_counter() - t0) * 1000.0, 2),
            summary=f"Stopped in code: reached maximum step limit ({MAX_AGENT_STEPS}/{MAX_AGENT_STEPS} tool steps).",
        ))
        return {
            **state,
            "steps": steps,
            "step_limit_reached": True,
            "loop_done": True,
            "proposed_action": None,
            "status": "STEP_LIMIT_REACHED",
            "final_summary": f"Agent stopped after reaching the code-enforced limit of {MAX_AGENT_STEPS} tool steps without completing a verified proposal.",
        }

    llm: BaseLLMClient = state["llm_client"]
    try:
        resp: LLMResponse = llm.invoke(messages, LLM_TOOL_SPECS)
    except Exception as exc:
        reason = f"LLM call failed ({type(exc).__name__}: {exc}); fell back to deterministic keyword router."
        steps.append(AgentStepTrace(
            step_number=len(steps) + 1,
            node="llm_agent",
            status="WARNING",
            duration_ms=round((time.perf_counter() - t0) * 1000.0, 2),
            summary=reason,
            details={"execution_mode": "fallback_keyword", "error": str(exc)},
        ))
        return {
            **state,
            "execution_mode": "fallback_keyword",
            "fallback_reason": reason,
            "proposed_action": None,
            "pending_tool_calls": [],
            "steps": steps,
        }

    if resp.tool_calls:
        assistant_msg = {
            "role": "assistant",
            "content": resp.content or "",
            "tool_calls": [
                {
                    "id": tc.id,
                    "type": "function",
                    "function": {"name": tc.name, "arguments": json.dumps(tc.arguments)},
                    **({"thought_signature": tc.thought_signature} if tc.thought_signature else {}),
                }
                for tc in resp.tool_calls
            ],
        }
        messages.append(assistant_msg)
        called_names = [tc.name for tc in resp.tool_calls]
        plan = list(state["plan"])
        for n in called_names:
            plan.append(f"LLM selected tool: {n}")
        steps.append(AgentStepTrace(
            step_number=len(steps) + 1,
            node="llm_agent",
            status="COMPLETED",
            duration_ms=round((time.perf_counter() - t0) * 1000.0, 2),
            summary=f"LLM chose next tool call(s): {', '.join(called_names)}",
            details={"execution_mode": "llm_tool_calling", "tool_calls": called_names},
        ))
        return {
            **state,
            "messages": messages,
            "plan": plan,
            "pending_tool_calls": [tc.model_dump() for tc in resp.tool_calls],
            "steps": steps,
        }

    # No tool calls -> LLM returned final answer
    final_text = (resp.content or "").strip() or "Completed read-only agent analysis."
    messages.append({"role": "assistant", "content": final_text})
    steps.append(AgentStepTrace(
        step_number=len(steps) + 1,
        node="llm_agent",
        status="COMPLETED",
        duration_ms=round((time.perf_counter() - t0) * 1000.0, 2),
        summary="LLM finished reasoning and returned final response.",
        details={"execution_mode": "llm_tool_calling"},
    ))
    return {
        **state,
        "messages": messages,
        "pending_tool_calls": [],
        "loop_done": True,
        "final_summary": final_text,
        "steps": steps,
    }


def _execute_single_llm_tool(
    tool_name: str,
    raw_args: Dict[str, Any],
    req: AgentExecuteRequest,
    outputs: Dict[str, Any],
    dry_run_store: Dict[str, Dict[str, Any]],
) -> tuple[Dict[str, Any], str, Dict[str, Any]]:
    """
    Validates arguments with strict Pydantic schema and executes a read-only/dry-run tool.
    Returns (tool_result_for_llm, trace_summary, state_updates).
    """
    if tool_name not in TOOL_ARGUMENT_MODELS:
        err = {
            "error": f"Tool '{tool_name}' is not permitted. Only read-only and dry-run tools are allowed.",
            "allowed_tools": list(TOOL_ARGUMENT_MODELS.keys()),
        }
        return err, f"Blocked disallowed tool call '{tool_name}'.", {}

    arg_model = TOOL_ARGUMENT_MODELS[tool_name]
    try:
        validated = arg_model.model_validate(raw_args or {})
    except ValidationError as ve:
        err = {
            "error": f"Invalid arguments for tool '{tool_name}': {ve.errors(include_url=False)}",
        }
        return err, f"Rejected invalid arguments for '{tool_name}'.", {}

    ctx = req.schedule_context

    if tool_name == "inspect_academic_state":
        info = tool_inspect_academic_state(ctx, req.current_entries)
        outputs["academic_state"] = info
        return info, (
            f"Inspected Dept #{info['department_id']}/Sem #{info['semester_id']}: "
            f"{info['course_offerings_count']} offerings, {info['faculty_count']} faculty, "
            f"{info['live_scheduled_entries']} live entries, {info['external_published_bookings_count']} external published slots."
        ), {}

    if tool_name == "lookup_entities":
        res = tool_lookup_entities(ctx, validated.query, validated.entity_type)
        return res, (
            f"Looked up '{validated.query}': {len(res['faculty_matches'])} faculty match(es), "
            f"{len(res['room_matches'])} room match(es)."
        ), {}

    if tool_name == "run_cpsat_optimizer_dry_run":
        opt = tool_run_cpsat_optimizer(ctx)
        outputs["optimization"] = opt
        proposed, val = _build_generate_artifact(req, opt)
        if val is not None:
            outputs["validation"] = val

        dry_run_id = None
        if proposed is not None:
            dry_run_id = f"DR-OPT-{len(dry_run_store) + 1}"
            dry_run_store[dry_run_id] = {
                "workflow_type": "OPTIMIZE_AND_AUDIT",
                "proposed_action": proposed,
            }

        llm_view = {
            "dry_run_id": dry_run_id,
            "solver_status": opt["solver_status"],
            "objective_score": opt["objective_score"],
            "solve_time_seconds": opt["solve_time_seconds"],
            "conflict_count": val["conflict_count"] if val is not None else opt["conflict_count"],
            "entries_count": opt["entries_count"],
            "active_rooms_used": opt["active_rooms_used"],
            "active_room_utilization_pct": opt["active_room_utilization_pct"],
            "faculty_preference_satisfaction_pct": opt["faculty_preference_satisfaction_pct"],
            "unscheduled_sessions": opt["unscheduled_sessions"],
            "warnings": opt["warnings"],
        }
        return llm_view, (
            f"Dry-run CP-SAT finished ({opt['solver_status']}, {llm_view['conflict_count']} conflicts"
            + (f", dry_run_id={dry_run_id}" if dry_run_id else "") + ")."
        ), {"workflow_type": "OPTIMIZE_AND_AUDIT"}

    if tool_name == "diagnose_infeasibility":
        opt = outputs.get("optimization") or {}
        unscheduled = opt.get("unscheduled_sessions", [])
        diag = tool_diagnose_infeasibility(ctx, unscheduled)
        outputs["diagnosis"] = diag
        return diag, f"Diagnosed {diag['infeasible_count']} infeasibility root cause(s).", {"workflow_type": "OPTIMIZE_AND_AUDIT"}

    if tool_name == "plan_disruption_recovery_dry_run":
        # Enforce strict no-guessing validation in code
        if validated.disruption_type == "FACULTY_LEAVE":
            if validated.affected_faculty_id is None or not any(f.id == validated.affected_faculty_id for f in ctx.faculty):
                return {
                    "error": "affected_faculty_id is missing or not found in schedule_context.faculty. Never guess; call ask_clarification.",
                    "available_faculty": [{"id": f.id, "name": f.name} for f in ctx.faculty[:25]],
                }, "Rejected disruption dry-run: invalid or missing faculty ID.", {}
        elif validated.disruption_type == "ROOM_UNAVAILABLE":
            if validated.affected_room_id is None or not any(r.id == validated.affected_room_id for r in ctx.rooms):
                return {
                    "error": "affected_room_id is missing or not found in schedule_context.rooms. Never guess; call ask_clarification.",
                    "available_rooms": [{"id": r.id, "room_number": r.room_number} for r in ctx.rooms[:25]],
                }, "Rejected disruption dry-run: invalid or missing room ID.", {}

        if validated.affected_day_of_week is None and not validated.all_week:
            return {
                "error": "Day of week is required: provide explicit affected_day_of_week (1=Mon..6=Sat) or set all_week=true if user explicitly said all week. Otherwise call ask_clarification.",
            }, "Rejected disruption dry-run: missing weekday / all_week scope.", {}

        eff_day = None if validated.all_week else validated.affected_day_of_week
        realloc = tool_plan_dynamic_reallocation(
            ctx,
            req.current_entries,
            disruption_type=validated.disruption_type,
            affected_faculty_id=validated.affected_faculty_id,
            affected_room_id=validated.affected_room_id,
            affected_day_of_week=eff_day,
            reason=validated.reason,
        )
        outputs["reallocation"] = realloc
        proposed, _sim_entries, val = _build_reallocation_artifact(
            req, validated.disruption_type, validated.reason, realloc
        )
        if val is not None:
            outputs["validation"] = val

        dry_run_id = None
        if proposed is not None:
            dry_run_id = f"DR-REC-{len(dry_run_store) + 1}"
            dry_run_store[dry_run_id] = {
                "workflow_type": "DISRUPTION_RECOVERY",
                "proposed_action": proposed,
            }

        llm_view = {
            "dry_run_id": dry_run_id,
            "disruption_type": validated.disruption_type,
            "affected_count": realloc["affected_count"],
            "planned_replacements_count": len(realloc.get("planned_replacements", [])),
            "unresolved_entries": realloc.get("unresolved_entries", []),
            "validation_valid": val["valid"] if val is not None else True,
            "conflict_count": val["conflict_count"] if val is not None else 0,
            "response_time_ms": realloc["response_time_ms"],
            "recurring_weekly_notice": "Applying recovery modifies the recurring weekly timetable (not a single-date override).",
        }
        return llm_view, (
            f"Dry-run recovery analyzed {realloc['affected_count']} affected class(es): "
            f"{llm_view['planned_replacements_count']} resolved, {len(llm_view['unresolved_entries'])} unresolved"
            + (f" (dry_run_id={dry_run_id})" if dry_run_id else "") + "."
        ), {"workflow_type": "DISRUPTION_RECOVERY"}

    if tool_name == "validate_live_schedule":
        val = tool_validate_schedule_guardrail(ctx, req.current_entries)
        outputs["validation"] = val
        proposed = _build_publish_artifact(req, val)
        dry_run_id = None
        if proposed is not None:
            dry_run_id = f"DR-PUB-{len(dry_run_store) + 1}"
            dry_run_store[dry_run_id] = {
                "workflow_type": "PUBLISH_CHECK",
                "proposed_action": proposed,
            }
        return {
            **val,
            "publish_dry_run_id": dry_run_id,
        }, f"Audited live schedule: {val['conflict_count']} hard conflicts.", {}

    if tool_name == "generate_utilization_report":
        rep = tool_generate_utilization_report(ctx, req.current_entries)
        outputs["utilization_report"] = rep
        return rep, "Generated utilization and workload report.", {"workflow_type": "UTILIZATION_REPORT"}

    if tool_name == "ask_clarification":
        return {
            "status": "NEEDS_CLARIFICATION",
            "question": validated.question,
            "options": validated.options,
        }, "Requested user clarification instead of guessing.", {
            "status": "NEEDS_CLARIFICATION",
            "clarification_question": validated.question,
            "clarification_options": list(validated.options),
            "final_summary": validated.question,
            "proposed_action": None,
            "loop_done": True,
        }

    if tool_name == "propose_action":
        artifact = dry_run_store.get(validated.dry_run_id)
        if not artifact:
            return {
                "error": (
                    f"Unknown dry_run_id '{validated.dry_run_id}'. You must reference a valid conflict-free "
                    "dry_run_id returned earlier in this run. The server builds all action payloads."
                ),
                "available_dry_run_ids": list(dry_run_store.keys()),
            }, f"Rejected propose_action with unknown dry_run_id '{validated.dry_run_id}'.", {}

        proposed_action: ProposedAction = artifact["proposed_action"]
        return {
            "accepted": True,
            "dry_run_id": validated.dry_run_id,
            "action_type": proposed_action.action_type,
            "impact_summary": proposed_action.impact_summary,
        }, f"Server built HITL proposal '{proposed_action.action_type}' from dry-run '{validated.dry_run_id}'.", {
            "proposed_action": proposed_action,
            "workflow_type": artifact["workflow_type"],
            "loop_done": True,
        }

    return {"error": f"Unhandled tool '{tool_name}'"}, f"Unhandled tool '{tool_name}'.", {}


def tool_executor_node(state: AgentState) -> AgentState:
    req = state["request"]
    steps = list(state["steps"])
    messages = list(state["messages"])
    outputs = dict(state["tool_outputs"])
    dry_run_store = dict(state["dry_run_store"])
    tool_steps = state["tool_steps"]

    workflow_type = state["workflow_type"]
    proposed_action = state["proposed_action"]
    status = state["status"]
    clarification_q = state["clarification_question"]
    clarification_opts = list(state["clarification_options"])
    final_summary = state["final_summary"]
    loop_done = state["loop_done"]
    step_limit_reached = state["step_limit_reached"]

    for tc in state["pending_tool_calls"]:
        if tool_steps >= MAX_AGENT_STEPS:
            step_limit_reached = True
            loop_done = True
            status = "STEP_LIMIT_REACHED"
            proposed_action = None
            final_summary = f"Agent halted in code after reaching the maximum limit of {MAX_AGENT_STEPS} tool steps."
            steps.append(AgentStepTrace(
                step_number=len(steps) + 1,
                node="tool_executor",
                status="WARNING",
                duration_ms=0.0,
                summary=final_summary,
            ))
            break

        t0 = time.perf_counter()
        tool_steps += 1
        t_name = str(tc.get("name", ""))
        t_id = str(tc.get("id", f"call_{tool_steps}"))
        t_args = tc.get("arguments") or {}

        result_obj, summary, updates = _execute_single_llm_tool(
            t_name, t_args, req, outputs, dry_run_store
        )
        duration_ms = round((time.perf_counter() - t0) * 1000.0, 2)
        had_error = isinstance(result_obj, dict) and "error" in result_obj

        steps.append(AgentStepTrace(
            step_number=len(steps) + 1,
            node="tool_executor",
            tool_name=t_name,
            status="WARNING" if had_error else "COMPLETED",
            duration_ms=duration_ms,
            summary=summary,
            details={"tool_step": tool_steps, "max_tool_steps": MAX_AGENT_STEPS, "result_preview": result_obj if had_error else None},
        ))
        messages.append({
            "role": "tool",
            "tool_call_id": t_id,
            "name": t_name,
            "content": json.dumps(result_obj),
        })

        if "workflow_type" in updates:
            workflow_type = updates["workflow_type"]
        if "proposed_action" in updates:
            proposed_action = updates["proposed_action"]
        if "status" in updates:
            status = updates["status"]
        if "clarification_question" in updates:
            clarification_q = updates["clarification_question"]
        if "clarification_options" in updates:
            clarification_opts = updates["clarification_options"]
        if "final_summary" in updates:
            final_summary = updates["final_summary"]
        if updates.get("loop_done"):
            loop_done = True
            break

    # If the model hit the 8-step cap without finishing cleanly, stop immediately in code
    if not loop_done and tool_steps >= MAX_AGENT_STEPS:
        step_limit_reached = True
        loop_done = True
        status = "STEP_LIMIT_REACHED"
        proposed_action = None
        final_summary = (
            f"Agent halted in code after executing {tool_steps}/{MAX_AGENT_STEPS} tool steps "
            "without reaching a final verified response."
        )
        steps.append(AgentStepTrace(
            step_number=len(steps) + 1,
            node="tool_executor",
            status="WARNING",
            duration_ms=0.0,
            summary=final_summary,
        ))

    return {
        **state,
        "workflow_type": workflow_type,
        "messages": messages,
        "pending_tool_calls": [],
        "tool_steps": tool_steps,
        "step_limit_reached": step_limit_reached,
        "loop_done": loop_done,
        "dry_run_store": dry_run_store,
        "steps": steps,
        "tool_outputs": outputs,
        "proposed_action": proposed_action,
        "status": status,
        "clarification_question": clarification_q,
        "clarification_options": clarification_opts,
        "final_summary": final_summary,
    }


# ============================================================================
# Deterministic Keyword Fallback Nodes (when LLM_API_KEY absent or LLM fails)
# ============================================================================

def fallback_planner_node(state: AgentState) -> AgentState:
    t0 = time.perf_counter()
    req = state["request"]
    wf, fac_id, room_id, day_of_week, disruption_type, clarification_q, clarification_opts = _resolve_workflow_and_targets(req)

    if clarification_q:
        steps = list(state["steps"])
        steps.append(AgentStepTrace(
            step_number=len(steps) + 1,
            node="fallback_planner",
            status="WARNING",
            duration_ms=round((time.perf_counter() - t0) * 1000.0, 2),
            summary="Clarification required before executing disruption recovery (no guessing).",
            details={
                "execution_mode": "fallback_keyword",
                "workflow_type": wf,
                "disruption_type": disruption_type,
                "clarification_question": clarification_q,
                "clarification_options": clarification_opts,
            },
        ))
        return {
            **state,
            "execution_mode": "fallback_keyword",
            "workflow_type": wf,
            "plan": ["Request clarification from user before modifying or analyzing ambiguous targets"],
            "steps": steps,
            "status": "NEEDS_CLARIFICATION",
            "clarification_question": clarification_q,
            "clarification_options": clarification_opts,
            "final_summary": clarification_q,
            "proposed_action": None,
        }

    if wf == "DISRUPTION_RECOVERY":
        plan = [
            "Inspect live university schedule and resource graph (inspect_academic_state)",
            f"Run batch Dynamic Reallocation for {disruption_type} (plan_disruption_recovery_dry_run)",
            "Verify zero hard conflicts across full batch and other published semester timetables",
            "Pause at Human-in-the-Loop checkpoint for Admin/HOD approval before mutating live DB",
        ]
    elif wf == "OPTIMIZE_AND_AUDIT":
        plan = [
            "Inspect academic hierarchy, elective groups, and room features (inspect_academic_state)",
            "Run Google OR-Tools CP-SAT optimizer in dry-run simulation (run_cpsat_optimizer_dry_run)",
            "If infeasible, diagnose root causes; if feasible, run independent conflict audit",
            "Pause at Human-in-the-Loop checkpoint to save exact previewed timetable",
        ]
    elif wf == "PUBLISH_CHECK":
        plan = [
            "Inspect live timetable entries (inspect_academic_state)",
            "Execute independent zero-conflict audit (validate_live_schedule)",
            "Evaluate classroom utilization & faculty preference satisfaction (generate_utilization_report)",
            "Verify ADMIN role and pause at Human-in-the-Loop checkpoint before publishing",
        ]
    else:
        plan = [
            "Inspect live university schedule and resource graph (inspect_academic_state)",
            "Run independent conflict audit (validate_live_schedule)",
            "Compute classroom utilization, faculty workload balance & recommendations (generate_utilization_report)",
        ]

    steps = list(state["steps"])
    steps.append(AgentStepTrace(
        step_number=len(steps) + 1,
        node="fallback_planner",
        status="COMPLETED",
        duration_ms=round((time.perf_counter() - t0) * 1000.0, 2),
        summary=f"Keyword fallback router selected workflow '{wf}' with {len(plan)} planned steps.",
        details={
            "execution_mode": "fallback_keyword",
            "fallback_reason": state["fallback_reason"],
            "workflow_type": wf,
            "detected_faculty_id": fac_id,
            "detected_room_id": room_id,
            "detected_day": day_of_week,
            "disruption_type": disruption_type,
        },
    ))

    tool_outputs = dict(state["tool_outputs"])
    tool_outputs["_targets"] = {
        "faculty_id": fac_id,
        "room_id": room_id,
        "day_of_week": day_of_week,
        "disruption_type": disruption_type,
    }
    return {
        **state,
        "execution_mode": "fallback_keyword",
        "workflow_type": wf,
        "plan": plan,
        "steps": steps,
        "tool_outputs": tool_outputs,
    }


def fallback_executor_node(state: AgentState) -> AgentState:
    req = state["request"]
    wf = state["workflow_type"]
    steps = list(state["steps"])
    outputs = dict(state["tool_outputs"])
    targets = outputs.get("_targets", {})
    tool_steps = state["tool_steps"]
    proposed: Optional[ProposedAction] = None

    t0 = time.perf_counter()
    state_info = tool_inspect_academic_state(req.schedule_context, req.current_entries)
    tool_steps += 1
    outputs["academic_state"] = state_info
    steps.append(AgentStepTrace(
        step_number=len(steps) + 1,
        node="fallback_executor",
        tool_name="inspect_academic_state",
        status="COMPLETED",
        duration_ms=round((time.perf_counter() - t0) * 1000.0, 2),
        summary=(
            f"Loaded {state_info['course_offerings_count']} offerings, "
            f"{state_info['elective_groups_count']} elective groups, "
            f"{state_info['faculty_count']} faculty, "
            f"{state_info['available_classrooms']} classrooms, {state_info['available_labs']} labs."
        ),
        details={k: v for k, v in state_info.items() if k not in ("faculty_roster", "room_roster")},
    ))

    if wf == "DISRUPTION_RECOVERY":
        disruption_type = targets.get("disruption_type", "FACULTY_LEAVE")
        t1 = time.perf_counter()
        realloc = tool_plan_dynamic_reallocation(
            req.schedule_context,
            req.current_entries,
            disruption_type=disruption_type,
            affected_faculty_id=targets.get("faculty_id"),
            affected_room_id=targets.get("room_id"),
            affected_day_of_week=targets.get("day_of_week"),
            reason=req.prompt[:180],
        )
        tool_steps += 1
        outputs["reallocation"] = realloc
        steps.append(AgentStepTrace(
            step_number=len(steps) + 1,
            node="fallback_executor",
            tool_name="plan_disruption_recovery_dry_run",
            status="COMPLETED",
            duration_ms=round((time.perf_counter() - t1) * 1000.0, 2),
            summary=(
                f"Analyzed {realloc['affected_count']} affected class(es) in {realloc['response_time_ms']} ms "
                f"(SLA < 10s: {'MET' if realloc['sla_under_10s_met'] else 'MISSED'})."
            ),
            details={
                "disruption_type": disruption_type,
                "affected_count": realloc["affected_count"],
                "response_time_ms": realloc["response_time_ms"],
                "fully_resolvable": realloc["fully_resolvable"],
            },
        ))

        t2 = time.perf_counter()
        proposed, _sim, val = _build_reallocation_artifact(req, disruption_type, req.prompt[:180], realloc)
        if val is not None:
            tool_steps += 1
            outputs["validation"] = val
            planned = realloc.get("planned_replacements", [])
            unresolved = realloc.get("unresolved_entries", [])
            steps.append(AgentStepTrace(
                step_number=len(steps) + 1,
                node="fallback_executor",
                tool_name="validate_live_schedule",
                status="COMPLETED" if val["valid"] else "WARNING",
                duration_ms=round((time.perf_counter() - t2) * 1000.0, 2),
                summary=(
                    f"Simulated batch recovery across {len(planned)} class(es): "
                    f"{val['conflict_count']} hard conflicts"
                    + (f", {len(unresolved)} unresolved" if unresolved else "") + "."
                ),
                details=val,
            ))

    elif wf == "OPTIMIZE_AND_AUDIT":
        t1 = time.perf_counter()
        opt = tool_run_cpsat_optimizer(req.schedule_context)
        tool_steps += 1
        outputs["optimization"] = opt
        steps.append(AgentStepTrace(
            step_number=len(steps) + 1,
            node="fallback_executor",
            tool_name="run_cpsat_optimizer_dry_run",
            status="COMPLETED" if opt["solver_status"] in ("OPTIMAL", "FEASIBLE") else "WARNING",
            duration_ms=round((time.perf_counter() - t1) * 1000.0, 2),
            summary=(
                f"OR-Tools CP-SAT finished ({opt['solver_status']}) in {opt['solve_time_seconds']}s — "
                f"{opt['conflict_count']} conflicts, {opt['faculty_preference_satisfaction_pct']}% pref satisfaction, "
                f"{opt['active_room_utilization_pct']}% active room utilization."
            ),
            details={k: v for k, v in opt.items() if k != "entries"},
        ))

        if opt["solver_status"] not in ("OPTIMAL", "FEASIBLE"):
            t2 = time.perf_counter()
            diag = tool_diagnose_infeasibility(req.schedule_context, opt.get("unscheduled_sessions", []))
            tool_steps += 1
            outputs["diagnosis"] = diag
            steps.append(AgentStepTrace(
                step_number=len(steps) + 1,
                node="fallback_executor",
                tool_name="diagnose_infeasibility",
                status="WARNING",
                duration_ms=round((time.perf_counter() - t2) * 1000.0, 2),
                summary=f"Identified {diag['infeasible_count']} bottleneck(s) with {len(diag['recommended_relaxations'])} relaxation suggestion(s).",
                details=diag,
            ))
        else:
            t2 = time.perf_counter()
            proposed, val = _build_generate_artifact(req, opt)
            if val is not None:
                tool_steps += 1
                outputs["validation"] = val
                steps.append(AgentStepTrace(
                    step_number=len(steps) + 1,
                    node="fallback_executor",
                    tool_name="validate_live_schedule",
                    status="COMPLETED" if val["valid"] else "WARNING",
                    duration_ms=round((time.perf_counter() - t2) * 1000.0, 2),
                    summary=f"Independent validator verified {opt['entries_count']} sessions: {val['conflict_count']} hard conflicts.",
                    details=val,
                ))

    elif wf == "PUBLISH_CHECK":
        t1 = time.perf_counter()
        val = tool_validate_schedule_guardrail(req.schedule_context, req.current_entries)
        tool_steps += 1
        outputs["validation"] = val
        steps.append(AgentStepTrace(
            step_number=len(steps) + 1,
            node="fallback_executor",
            tool_name="validate_live_schedule",
            status="COMPLETED" if val["valid"] else "WARNING",
            duration_ms=round((time.perf_counter() - t1) * 1000.0, 2),
            summary=f"Pre-publish conflict audit: {val['conflict_count']} hard conflicts.",
            details=val,
        ))

        t2 = time.perf_counter()
        rep = tool_generate_utilization_report(req.schedule_context, req.current_entries)
        tool_steps += 1
        outputs["utilization_report"] = rep
        steps.append(AgentStepTrace(
            step_number=len(steps) + 1,
            node="fallback_executor",
            tool_name="generate_utilization_report",
            status="COMPLETED",
            duration_ms=round((time.perf_counter() - t2) * 1000.0, 2),
            summary="Computed pre-publish utilization and preference satisfaction summary.",
            details=rep,
        ))
        proposed = _build_publish_artifact(req, val)

    else:  # UTILIZATION_REPORT
        t1 = time.perf_counter()
        val = tool_validate_schedule_guardrail(req.schedule_context, req.current_entries)
        tool_steps += 1
        outputs["validation"] = val
        steps.append(AgentStepTrace(
            step_number=len(steps) + 1,
            node="fallback_executor",
            tool_name="validate_live_schedule",
            status="COMPLETED" if val["valid"] else "WARNING",
            duration_ms=round((time.perf_counter() - t1) * 1000.0, 2),
            summary=f"Live schedule hard-constraint audit: {val['conflict_count']} conflicts.",
            details=val,
        ))

        t2 = time.perf_counter()
        rep = tool_generate_utilization_report(req.schedule_context, req.current_entries)
        tool_steps += 1
        outputs["utilization_report"] = rep
        steps.append(AgentStepTrace(
            step_number=len(steps) + 1,
            node="fallback_executor",
            tool_name="generate_utilization_report",
            status="COMPLETED",
            duration_ms=round((time.perf_counter() - t2) * 1000.0, 2),
            summary="Generated executive classroom utilization & faculty workload report.",
            details=rep,
        ))

    return {
        **state,
        "tool_steps": tool_steps,
        "steps": steps,
        "tool_outputs": outputs,
        "proposed_action": proposed,
    }


def verifier_guardrail_node(state: AgentState) -> AgentState:
    t0 = time.perf_counter()
    req = state["request"]
    checks = list(state["guardrail_checks"])
    steps = list(state["steps"])
    outputs = state["tool_outputs"]
    proposed = state["proposed_action"]
    tool_steps = state["tool_steps"]
    step_limit_reached = state["step_limit_reached"]

    # Guardrail 3: Code-enforced Step Budget (<= 8 tool steps)
    within_budget = (not step_limit_reached) and (tool_steps <= MAX_AGENT_STEPS)
    checks.append(GuardrailCheck(
        rule_id="GR-03",
        name="Execution Step Budget Guardrail",
        passed=within_budget,
        message=(
            f"Completed within step budget ({tool_steps}/{MAX_AGENT_STEPS} tool steps)."
            if within_budget
            else f"Halted in code at step limit ({tool_steps}/{MAX_AGENT_STEPS} tool steps); mutation withheld."
        ),
    ))
    if not within_budget:
        proposed = None

    # Guardrail 4: Zero-Conflict Invariant Gate
    val = outputs.get("validation")
    zero_conflicts = True if val is None else bool(val.get("valid", False))
    checks.append(GuardrailCheck(
        rule_id="GR-04",
        name="Zero-Conflict Hard Invariant",
        passed=zero_conflicts,
        message="Independent validator confirmed 0 hard constraint violations."
        if zero_conflicts else f"Blocked mutation: {val.get('conflict_count')} hard conflict(s) detected.",
    ))
    if not zero_conflicts:
        proposed = None

    # Guardrail 5: Action-specific Role Gate + Human-in-the-Loop Mutation Gate
    if state["status"] == "NEEDS_CLARIFICATION":
        status = "NEEDS_CLARIFICATION"
        proposed = None
        checks.append(GuardrailCheck(
            rule_id="GR-05",
            name="Human-in-the-Loop (HITL) Mutation Gate",
            passed=True,
            message="Clarification requested — no assumptions made and no database mutation proposed.",
        ))
    elif step_limit_reached:
        status = "STEP_LIMIT_REACHED"
        proposed = None
        checks.append(GuardrailCheck(
            rule_id="GR-05",
            name="Human-in-the-Loop (HITL) Mutation Gate",
            passed=True,
            message="Step limit reached — no database mutation proposed.",
        ))
    elif proposed is not None:
        actor_role = req.actor_role.upper()
        if actor_role not in proposed.allowed_roles:
            checks.append(GuardrailCheck(
                rule_id="GR-05",
                name="Action Privilege & HITL Mutation Gate",
                passed=False,
                message=f"Action '{proposed.action_type}' requires roles {proposed.allowed_roles}, but actor is '{actor_role}'. Mutation withheld.",
            ))
            proposed = None
            status = "COMPLETED"
        else:
            checks.append(GuardrailCheck(
                rule_id="GR-05",
                name="Human-in-the-Loop (HITL) Mutation Gate",
                passed=True,
                message=f"Paused before executing '{proposed.action_type}'. Explicit human approval required to commit DB changes.",
            ))
            status = "AWAITING_HUMAN_APPROVAL"
    else:
        status = "COMPLETED"
        checks.append(GuardrailCheck(
            rule_id="GR-05",
            name="Human-in-the-Loop (HITL) Mutation Gate",
            passed=True,
            message="Read-only workflow completed — no database mutation requested.",
        ))

    # Build final summary (preserve explicit LLM / clarification / step-limit summary when present)
    summary = state["final_summary"]
    wf = state["workflow_type"]
    if not summary:
        if wf == "DISRUPTION_RECOVERY":
            realloc = outputs.get("reallocation", {})
            planned = realloc.get("planned_replacements", [])
            unresolved = realloc.get("unresolved_entries", [])
            if proposed:
                summary = (
                    f"Disruption Recovery Agent analyzed {realloc.get('affected_count', 0)} affected class(es) in "
                    f"{realloc.get('response_time_ms', 0)} ms: {len(planned)} resolved cleanly"
                    + (f", {len(unresolved)} unresolved" if unresolved else "")
                    + f". Note: approval updates the recurring weekly timetable. {proposed.impact_summary}"
                )
            elif unresolved:
                reasons = "; ".join(f"{u['course_code']} ({u['section_name']} @ {u['current_slot_label']}): {u['reason']}" for u in unresolved)
                summary = (
                    f"Disruption Recovery Agent found {realloc.get('affected_count', 0)} affected class(es), "
                    f"but none could be resolved without violating qualifications or conflicts. Unresolved: {reasons}"
                )
            else:
                summary = (
                    f"Disruption Recovery Agent checked {realloc.get('affected_count', 0)} affected class(es) in "
                    f"{realloc.get('response_time_ms', 0)} ms. No affected entries required reallocation."
                )
        elif wf == "OPTIMIZE_AND_AUDIT":
            opt = outputs.get("optimization", {})
            if proposed:
                summary = (
                    f"Optimization Agent simulated an {opt.get('solver_status')} schedule ({opt.get('entries_count')} sessions, "
                    f"0 conflicts, {opt.get('faculty_preference_satisfaction_pct')}% faculty preference satisfaction, "
                    f"{opt.get('active_room_utilization_pct')}% active room utilization). "
                    f"Click 'Approve & Execute' to save this exact previewed timetable."
                )
            else:
                diag = outputs.get("diagnosis", {})
                summary = (
                    f"Optimization Agent detected an INFEASIBLE scheduling scenario and generated "
                    f"{len(diag.get('recommended_relaxations', []))} concrete constraint relaxation suggestion(s)."
                )
        elif wf == "PUBLISH_CHECK":
            if proposed:
                summary = f"Pre-Publish Verification passed with 0 conflicts. Ready for Admin approval to publish Timetable #{req.timetable_id}."
            else:
                summary = "Pre-Publish Verification completed. Either conflicts exist or ADMIN role is required to publish."
        else:
            rep = outputs.get("utilization_report", {})
            recs = rep.get("executive_recommendations", [])
            summary = " ".join(recs) if recs else rep.get("summary", "Executive audit completed.")

    steps.append(AgentStepTrace(
        step_number=len(steps) + 1,
        node="verifier_guardrail",
        status="COMPLETED" if status not in ("STEP_LIMIT_REACHED", "BLOCKED_BY_GUARDRAIL") else "WARNING",
        duration_ms=round((time.perf_counter() - t0) * 1000.0, 2),
        summary=f"Safety verification finished — mode: {state['execution_mode']}, final status: {status}.",
        details={
            "execution_mode": state["execution_mode"],
            "fallback_reason": state["fallback_reason"],
            "tool_steps_used": tool_steps,
        },
    ))

    return {
        **state,
        "guardrail_checks": checks,
        "steps": steps,
        "proposed_action": proposed,
        "status": status,
        "final_summary": summary,
    }


# ============================================================================
# Graph Conditional Routers
# ============================================================================

def _route_after_input_guardrail(state: AgentState) -> str:
    if state["status"] == "BLOCKED_BY_GUARDRAIL":
        return END
    if state["execution_mode"] == "llm_tool_calling" and state["llm_client"] is not None:
        return "llm_agent"
    return "fallback_planner"


def _route_after_llm_agent(state: AgentState) -> str:
    if state["execution_mode"] == "fallback_keyword":
        return "fallback_planner"
    if state["step_limit_reached"] or state["loop_done"]:
        return "verifier_guardrail"
    if state["pending_tool_calls"]:
        return "tool_executor"
    return "verifier_guardrail"


def _route_after_tool_executor(state: AgentState) -> str:
    if state["status"] == "NEEDS_CLARIFICATION" or state["step_limit_reached"] or state["loop_done"]:
        return "verifier_guardrail"
    return "llm_agent"


def _route_after_fallback_planner(state: AgentState) -> str:
    if state["status"] == "NEEDS_CLARIFICATION":
        return "verifier_guardrail"
    return "fallback_executor"


def _build_compiled_graph():
    graph = StateGraph(AgentState)
    graph.add_node("input_guardrail", input_guardrail_node)
    graph.add_node("llm_agent", llm_agent_node)
    graph.add_node("tool_executor", tool_executor_node)
    graph.add_node("fallback_planner", fallback_planner_node)
    graph.add_node("fallback_executor", fallback_executor_node)
    graph.add_node("verifier_guardrail", verifier_guardrail_node)

    graph.set_entry_point("input_guardrail")
    graph.add_conditional_edges(
        "input_guardrail",
        _route_after_input_guardrail,
        {"llm_agent": "llm_agent", "fallback_planner": "fallback_planner", END: END},
    )
    graph.add_conditional_edges(
        "llm_agent",
        _route_after_llm_agent,
        {
            "tool_executor": "tool_executor",
            "fallback_planner": "fallback_planner",
            "verifier_guardrail": "verifier_guardrail",
        },
    )
    graph.add_conditional_edges(
        "tool_executor",
        _route_after_tool_executor,
        {"llm_agent": "llm_agent", "verifier_guardrail": "verifier_guardrail"},
    )
    graph.add_conditional_edges(
        "fallback_planner",
        _route_after_fallback_planner,
        {"fallback_executor": "fallback_executor", "verifier_guardrail": "verifier_guardrail"},
    )
    graph.add_edge("fallback_executor", "verifier_guardrail")
    graph.add_edge("verifier_guardrail", END)
    return graph.compile()


COMPILED_AGENT_GRAPH = _build_compiled_graph()


def run_agent_workflow(
    req: AgentExecuteRequest,
    llm_client: Optional[BaseLLMClient] = None,
) -> AgentExecuteResponse:
    t0 = time.perf_counter()
    run_id = f"AGT-{uuid.uuid4().hex[:8].upper()}"

    if llm_client is not None:
        resolved_client = llm_client
        provider_label = getattr(llm_client, "provider_label", "injected-llm")
        initial_fb_reason = None
    else:
        resolved_client, label_or_reason = create_llm_client_from_env()
        if resolved_client is not None:
            provider_label = label_or_reason
            initial_fb_reason = None
        else:
            provider_label = "none"
            initial_fb_reason = label_or_reason

    initial_state: AgentState = {
        "run_id": run_id,
        "request": req,
        "llm_client": resolved_client,
        "llm_provider_label": provider_label,
        "execution_mode": "llm_tool_calling" if resolved_client is not None else "fallback_keyword",
        "fallback_reason": initial_fb_reason,
        "workflow_type": "AUTO",
        "plan": [],
        "messages": [],
        "pending_tool_calls": [],
        "tool_steps": 0,
        "step_limit_reached": False,
        "loop_done": False,
        "dry_run_store": {},
        "steps": [],
        "guardrail_checks": [],
        "tool_outputs": {},
        "proposed_action": None,
        "final_summary": "",
        "clarification_question": None,
        "clarification_options": [],
        "status": "RUNNING",
        "blocked_reason": None,
    }

    final_state = COMPILED_AGENT_GRAPH.invoke(initial_state, config={"recursion_limit": 35})
    total_ms = round((time.perf_counter() - t0) * 1000.0, 2)

    exec_report = {
        k: v for k, v in final_state["tool_outputs"].items()
        if k != "_targets"
    }
    if "optimization" in exec_report and isinstance(exec_report["optimization"], dict):
        exec_report["optimization"] = {
            k: v for k, v in exec_report["optimization"].items() if k != "entries"
        }

    return AgentExecuteResponse(
        run_id=run_id,
        workflow_type=final_state["workflow_type"],
        execution_mode=final_state["execution_mode"],
        fallback_reason=final_state["fallback_reason"],
        tool_steps_used=final_state["tool_steps"],
        status=final_state["status"],
        total_duration_ms=total_ms,
        plan=final_state["plan"],
        steps=final_state["steps"],
        guardrail_checks=final_state["guardrail_checks"],
        final_summary=final_state["final_summary"],
        clarification_question=final_state["clarification_question"],
        clarification_options=final_state["clarification_options"],
        executive_report=exec_report,
        proposed_action=final_state["proposed_action"],
    )


def get_agent_capabilities() -> Dict[str, Any]:
    client, label_or_reason = create_llm_client_from_env()
    return {
        "framework": "LangGraph StateGraph (Cyclic LLM Tool-Calling + Keyword Fallback)",
        "nodes": [
            "input_guardrail",
            "llm_agent",
            "tool_executor",
            "fallback_planner",
            "fallback_executor",
            "verifier_guardrail",
        ],
        "max_step_budget": MAX_AGENT_STEPS,
        "human_in_the_loop_enforced": True,
        "llm_configured": client is not None,
        "llm_provider": label_or_reason if client is not None else None,
        "execution_mode_default": "llm_tool_calling" if client is not None else "fallback_keyword",
        "fallback_note": None if client is not None else label_or_reason,
        "tools": TOOL_REGISTRY_DOCS,
    }

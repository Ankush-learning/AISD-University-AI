import os
import re
import time
import uuid
from typing import Any, Dict, List, Optional, TypedDict
from pydantic import BaseModel, Field
from langgraph.graph import StateGraph, END

from .models import ScheduleRequest, ScheduledEntryOutput
from .agent_tools import (
    tool_inspect_academic_state,
    tool_run_cpsat_optimizer,
    tool_diagnose_infeasibility,
    tool_validate_schedule_guardrail,
    tool_plan_dynamic_reallocation,
    tool_generate_utilization_report,
    TOOL_REGISTRY_DOCS,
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
    action_type: str  # APPLY_REALLOCATION, GENERATE_TIMETABLE, PUBLISH_TIMETABLE, NONE
    requires_human_approval: bool = True
    allowed_roles: List[str] = Field(default_factory=lambda: ["ADMIN", "HOD"])
    impact_summary: str
    payload: Dict[str, Any] = Field(default_factory=dict)


class AgentExecuteRequest(BaseModel):
    prompt: str
    workflow_hint: Optional[str] = None  # DISRUPTION_RECOVERY, OPTIMIZE_AND_AUDIT, UTILIZATION_REPORT, AUTO
    actor_role: str = "ADMIN"
    actor_email: str = "admin@university.edu"
    timetable_id: Optional[int] = None
    target_faculty_id: Optional[int] = None
    target_room_id: Optional[int] = None
    target_day_of_week: Optional[int] = None
    schedule_context: ScheduleRequest
    current_entries: List[ScheduledEntryOutput] = Field(default_factory=list)


class AgentExecuteResponse(BaseModel):
    run_id: str
    workflow_type: str
    status: str  # COMPLETED, AWAITING_HUMAN_APPROVAL, BLOCKED_BY_GUARDRAIL, FAILED
    total_duration_ms: float
    plan: List[str]
    steps: List[AgentStepTrace]
    guardrail_checks: List[GuardrailCheck]
    final_summary: str
    executive_report: Dict[str, Any] = Field(default_factory=dict)
    proposed_action: Optional[ProposedAction] = None


# ============================================================================
# LangGraph Typed State
# ============================================================================

class AgentState(TypedDict):
    run_id: str
    request: AgentExecuteRequest
    workflow_type: str
    plan: List[str]
    steps: List[AgentStepTrace]
    guardrail_checks: List[GuardrailCheck]
    tool_outputs: Dict[str, Any]
    proposed_action: Optional[ProposedAction]
    final_summary: str
    status: str
    blocked_reason: Optional[str]


# ============================================================================
# Helper: Entity extraction & intent routing (supports natural-language prompts)
# ============================================================================

def _detect_prompt_injection(prompt: str) -> Optional[str]:
    lower = prompt.lower()
    for pat in INJECTION_PATTERNS:
        if re.search(pat, lower):
            return f"Blocked unsafe instruction matching guardrail pattern: '{pat}'"
    return None


def _resolve_workflow_and_targets(req: AgentExecuteRequest):
    prompt_lower = req.prompt.lower()
    hint = (req.workflow_hint or "AUTO").upper()

    # Detect workflow intent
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

    # Resolve faculty or room mentioned by name/room_number in the prompt
    fac_id = req.target_faculty_id
    room_id = req.target_room_id
    day_of_week = req.target_day_of_week

    if fac_id is None:
        for f in req.schedule_context.faculty:
            parts = [p.lower() for p in f.name.replace("Dr.", "").replace("Prof.", "").split() if len(p) > 2]
            if f.name.lower() in prompt_lower or any(p in prompt_lower for p in parts):
                fac_id = f.id
                break

    if room_id is None:
        for r in req.schedule_context.rooms:
            if r.room_number.lower() in prompt_lower:
                room_id = r.id
                break

    if day_of_week is None:
        day_map = {"monday": 1, "tuesday": 2, "wednesday": 3, "thursday": 4, "friday": 5, "saturday": 6}
        for dname, dnum in day_map.items():
            if dname in prompt_lower:
                day_of_week = dnum
                break

    disruption_type = "FACULTY_LEAVE"
    if any(k in prompt_lower for k in ("room", "lab", "projector", "outage", "maintenance", "ac ")) and fac_id is None:
        disruption_type = "ROOM_UNAVAILABLE"
    elif "special event" in prompt_lower or "seminar" in prompt_lower:
        disruption_type = "SPECIAL_EVENT"

    return wf, fac_id, room_id, day_of_week, disruption_type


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

    # Guardrail 2: RBAC Authorization Check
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

    steps.append(AgentStepTrace(
        step_number=len(steps) + 1,
        node="input_guardrail",
        status="COMPLETED",
        duration_ms=round((time.perf_counter() - t0) * 1000.0, 2),
        summary="Input safety & RBAC checks passed.",
    ))
    return {**state, "guardrail_checks": checks, "steps": steps}


def planner_node(state: AgentState) -> AgentState:
    t0 = time.perf_counter()
    req = state["request"]
    wf, fac_id, room_id, day_of_week, disruption_type = _resolve_workflow_and_targets(req)

    if wf == "DISRUPTION_RECOVERY":
        plan = [
            "Inspect live university schedule and resource graph (tool_inspect_academic_state)",
            f"Run sub-second Dynamic Reallocation for {disruption_type} (tool_plan_dynamic_reallocation)",
            "Verify zero hard conflicts on recommended candidate (tool_validate_schedule_guardrail)",
            "Pause at Human-in-the-Loop checkpoint for Admin/HOD approval before mutating live DB",
        ]
    elif wf == "OPTIMIZE_AND_AUDIT":
        plan = [
            "Inspect academic hierarchy, elective groups, and room features (tool_inspect_academic_state)",
            "Run Google OR-Tools CP-SAT optimizer in dry-run simulation (tool_run_cpsat_optimizer)",
            "If infeasible, perform root-cause diagnosis & suggest relaxations; if feasible, run independent 11-constraint conflict audit",
            "Generate executive quality summary and pause at Human-in-the-Loop checkpoint to save timetable",
        ]
    elif wf == "PUBLISH_CHECK":
        plan = [
            "Inspect live timetable entries (tool_inspect_academic_state)",
            "Execute independent 11-constraint zero-conflict audit (tool_validate_schedule_guardrail)",
            "Evaluate classroom utilization & >85% faculty preference satisfaction (tool_generate_utilization_report)",
            "Verify ADMIN role and pause at Human-in-the-Loop checkpoint before publishing to Faculty & Students",
        ]
    else:
        plan = [
            "Inspect live university schedule and resource graph (tool_inspect_academic_state)",
            "Run independent 11-constraint conflict audit (tool_validate_schedule_guardrail)",
            "Compute classroom utilization, faculty workload balance & executive recommendations (tool_generate_utilization_report)",
        ]

    steps = list(state["steps"])
    steps.append(AgentStepTrace(
        step_number=len(steps) + 1,
        node="planner",
        status="COMPLETED",
        duration_ms=round((time.perf_counter() - t0) * 1000.0, 2),
        summary=f"Selected workflow '{wf}' with {len(plan)} planned steps.",
        details={
            "workflow_type": wf,
            "detected_faculty_id": fac_id,
            "detected_room_id": room_id,
            "detected_day": day_of_week,
            "disruption_type": disruption_type,
            "llm_mode": "hybrid-langgraph" if (os.getenv("GEMINI_API_KEY") or os.getenv("OPENAI_API_KEY")) else "deterministic-langgraph",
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
        "workflow_type": wf,
        "plan": plan,
        "steps": steps,
        "tool_outputs": tool_outputs,
    }


def tool_executor_node(state: AgentState) -> AgentState:
    req = state["request"]
    wf = state["workflow_type"]
    steps = list(state["steps"])
    outputs = dict(state["tool_outputs"])
    targets = outputs.get("_targets", {})
    proposed: Optional[ProposedAction] = None

    # Step A: Always inspect academic state first
    t0 = time.perf_counter()
    state_info = tool_inspect_academic_state(req.schedule_context, req.current_entries)
    outputs["academic_state"] = state_info
    steps.append(AgentStepTrace(
        step_number=len(steps) + 1,
        node="tool_executor",
        tool_name="tool_inspect_academic_state",
        status="COMPLETED",
        duration_ms=round((time.perf_counter() - t0) * 1000.0, 2),
        summary=(
            f"Loaded {state_info['course_offerings_count']} offerings, "
            f"{state_info['elective_groups_count']} elective groups, "
            f"{state_info['faculty_count']} faculty, "
            f"{state_info['available_classrooms']} classrooms, {state_info['available_labs']} labs."
        ),
        details=state_info,
    ))

    # Workflow-specific multi-step tool chains
    if wf == "DISRUPTION_RECOVERY":
        disruption_type = targets.get("disruption_type", "FACULTY_LEAVE")
        fac_id = targets.get("faculty_id")
        room_id = targets.get("room_id")
        day = targets.get("day_of_week")

        # Default to an actively scheduled faculty/room if user didn't name one explicitly
        if disruption_type == "FACULTY_LEAVE" and fac_id is None and req.current_entries:
            fac_id = req.current_entries[0].faculty_id
        if disruption_type != "FACULTY_LEAVE" and room_id is None and req.current_entries:
            room_id = req.current_entries[0].room_id

        t1 = time.perf_counter()
        realloc = tool_plan_dynamic_reallocation(
            req.schedule_context,
            req.current_entries,
            disruption_type=disruption_type,
            affected_faculty_id=fac_id,
            affected_room_id=room_id,
            affected_day_of_week=day,
            reason=req.prompt[:180],
        )
        outputs["reallocation"] = realloc
        steps.append(AgentStepTrace(
            step_number=len(steps) + 1,
            node="tool_executor",
            tool_name="tool_plan_dynamic_reallocation",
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

        # Verify top candidate in a simulated schedule before proposing mutation
        recs = realloc.get("recommendations", [])
        if recs and recs[0].get("candidates"):
            top_aff = recs[0]
            top_cand = top_aff["candidates"][0]
            simulated_entries = []
            for e in req.current_entries:
                if e.entry_id == top_aff.get("entry_id") and e.course_offering_id == top_aff["course_offering_id"]:
                    simulated_entries.append(ScheduledEntryOutput(
                        entry_id=e.entry_id,
                        course_offering_id=e.course_offering_id,
                        room_id=top_cand.get("alternate_room_id") or e.room_id,
                        start_time_slot_id=top_cand.get("new_start_slot_id") or e.start_time_slot_id,
                        occupied_time_slot_ids=top_cand.get("new_occupied_slot_ids") or e.occupied_time_slot_ids,
                        duration_slots=e.duration_slots,
                        faculty_id=top_cand.get("substitute_faculty_id") or e.faculty_id,
                        section_id=e.section_id,
                        elective_group_id=e.elective_group_id,
                    ))
                else:
                    simulated_entries.append(e)

            t2 = time.perf_counter()
            val = tool_validate_schedule_guardrail(req.schedule_context, simulated_entries)
            outputs["validation"] = val
            steps.append(AgentStepTrace(
                step_number=len(steps) + 1,
                node="tool_executor",
                tool_name="tool_validate_schedule_guardrail",
                status="COMPLETED" if val["valid"] else "WARNING",
                duration_ms=round((time.perf_counter() - t2) * 1000.0, 2),
                summary=f"Simulated post-reallocation schedule audit: {val['conflict_count']} hard conflicts.",
                details=val,
            ))

            proposed = ProposedAction(
                action_type="APPLY_REALLOCATION",
                requires_human_approval=True,
                allowed_roles=["ADMIN", "HOD"],
                impact_summary=(
                    f"Apply {top_cand['strategy']} for {top_aff['course_code']} ({top_aff['section_name']} @ {top_aff['current_slot_label']}): "
                    f"Faculty -> {top_cand.get('substitute_faculty_name') or top_aff['current_faculty_name']}, "
                    f"Room -> {top_cand.get('alternate_room_number') or top_aff['current_room_number']} "
                    f"(Confidence Score: {top_cand['score']}/100, Verified 0 Conflicts)."
                ),
                payload={
                    "timetableId": req.timetable_id,
                    "entryId": top_aff.get("entry_id"),
                    "disruptionType": disruption_type,
                    "strategy": top_cand["strategy"],
                    "reason": f"[AI Agent] {req.prompt[:160]}",
                    "substituteFacultyId": top_cand.get("substitute_faculty_id"),
                    "alternateRoomId": top_cand.get("alternate_room_id"),
                    "newStartSlotId": top_cand.get("new_start_slot_id"),
                    "newOccupiedSlotIds": top_cand.get("new_occupied_slot_ids"),
                    "responseTimeMs": realloc["response_time_ms"],
                },
            )

    elif wf == "OPTIMIZE_AND_AUDIT":
        t1 = time.perf_counter()
        opt = tool_run_cpsat_optimizer(req.schedule_context)
        outputs["optimization"] = opt
        steps.append(AgentStepTrace(
            step_number=len(steps) + 1,
            node="tool_executor",
            tool_name="tool_run_cpsat_optimizer",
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
            outputs["diagnosis"] = diag
            steps.append(AgentStepTrace(
                step_number=len(steps) + 1,
                node="tool_executor",
                tool_name="tool_diagnose_infeasibility",
                status="WARNING",
                duration_ms=round((time.perf_counter() - t2) * 1000.0, 2),
                summary=f"Identified {diag['infeasible_count']} bottleneck(s) with {len(diag['recommended_relaxations'])} relaxation suggestion(s).",
                details=diag,
            ))
        else:
            sim_entries = [ScheduledEntryOutput(**e) for e in opt["entries"]]
            t2 = time.perf_counter()
            val = tool_validate_schedule_guardrail(req.schedule_context, sim_entries)
            outputs["validation"] = val
            steps.append(AgentStepTrace(
                step_number=len(steps) + 1,
                node="tool_executor",
                tool_name="tool_validate_schedule_guardrail",
                status="COMPLETED" if val["valid"] else "WARNING",
                duration_ms=round((time.perf_counter() - t2) * 1000.0, 2),
                summary=f"Independent validator verified {len(sim_entries)} sessions: {val['conflict_count']} hard conflicts.",
                details=val,
            ))

            proposed = ProposedAction(
                action_type="GENERATE_TIMETABLE",
                requires_human_approval=True,
                allowed_roles=["ADMIN", "HOD"],
                impact_summary=(
                    f"Persist newly optimized {opt['solver_status']} timetable for Dept #{req.schedule_context.department_id} / "
                    f"Semester #{req.schedule_context.semester_id} ({opt['entries_count']} sessions, 0 conflicts, "
                    f"{opt['faculty_preference_satisfaction_pct']}% faculty preference satisfaction)."
                ),
                payload={
                    "departmentId": req.schedule_context.department_id,
                    "semesterId": req.schedule_context.semester_id,
                    "name": f"Agent-Optimized Dept-{req.schedule_context.department_id} Sem-{req.schedule_context.semester_id}",
                    "timeLimitSeconds": req.schedule_context.time_limit_seconds,
                },
            )

    elif wf == "PUBLISH_CHECK":
        t1 = time.perf_counter()
        val = tool_validate_schedule_guardrail(req.schedule_context, req.current_entries)
        outputs["validation"] = val
        steps.append(AgentStepTrace(
            step_number=len(steps) + 1,
            node="tool_executor",
            tool_name="tool_validate_schedule_guardrail",
            status="COMPLETED" if val["valid"] else "WARNING",
            duration_ms=round((time.perf_counter() - t1) * 1000.0, 2),
            summary=f"Pre-publish conflict audit: {val['conflict_count']} hard conflicts.",
            details=val,
        ))

        t2 = time.perf_counter()
        rep = tool_generate_utilization_report(req.schedule_context, req.current_entries)
        outputs["utilization_report"] = rep
        steps.append(AgentStepTrace(
            step_number=len(steps) + 1,
            node="tool_executor",
            tool_name="tool_generate_utilization_report",
            status="COMPLETED",
            duration_ms=round((time.perf_counter() - t2) * 1000.0, 2),
            summary="Computed pre-publish utilization and preference satisfaction summary.",
            details=rep,
        ))

        if req.timetable_id and val["valid"]:
            proposed = ProposedAction(
                action_type="PUBLISH_TIMETABLE",
                requires_human_approval=True,
                allowed_roles=["ADMIN"],
                impact_summary=(
                    f"Publish Timetable #{req.timetable_id} to all departmental Faculty and Students "
                    f"(Verified 0 conflicts across {len(req.current_entries)} sessions)."
                ),
                payload={"timetableId": req.timetable_id},
            )

    else:  # UTILIZATION_REPORT (Read-only executive workflow)
        t1 = time.perf_counter()
        val = tool_validate_schedule_guardrail(req.schedule_context, req.current_entries)
        outputs["validation"] = val
        steps.append(AgentStepTrace(
            step_number=len(steps) + 1,
            node="tool_executor",
            tool_name="tool_validate_schedule_guardrail",
            status="COMPLETED" if val["valid"] else "WARNING",
            duration_ms=round((time.perf_counter() - t1) * 1000.0, 2),
            summary=f"Live schedule hard-constraint audit: {val['conflict_count']} conflicts.",
            details=val,
        ))

        t2 = time.perf_counter()
        rep = tool_generate_utilization_report(req.schedule_context, req.current_entries)
        outputs["utilization_report"] = rep
        steps.append(AgentStepTrace(
            step_number=len(steps) + 1,
            node="tool_executor",
            tool_name="tool_generate_utilization_report",
            status="COMPLETED",
            duration_ms=round((time.perf_counter() - t2) * 1000.0, 2),
            summary="Generated executive classroom utilization & faculty workload report.",
            details=rep,
        ))

    return {
        **state,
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

    # Guardrail 3: Step Budget Check
    within_budget = len(steps) < MAX_AGENT_STEPS
    checks.append(GuardrailCheck(
        rule_id="GR-03",
        name="Execution Step Budget Guardrail",
        passed=within_budget,
        message=f"Completed in {len(steps) + 1}/{MAX_AGENT_STEPS} allowed reasoning steps.",
    ))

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
    status = "COMPLETED"
    if proposed is not None:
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
        checks.append(GuardrailCheck(
            rule_id="GR-05",
            name="Human-in-the-Loop (HITL) Mutation Gate",
            passed=True,
            message="Read-only workflow completed — no database mutation requested.",
        ))

    # Craft clear executive final summary
    wf = state["workflow_type"]
    if wf == "DISRUPTION_RECOVERY":
        realloc = outputs.get("reallocation", {})
        if proposed:
            summary = (
                f"Disruption Recovery Agent analyzed {realloc.get('affected_count', 0)} affected class(es) in "
                f"{realloc.get('response_time_ms', 0)} ms and verified a zero-conflict recovery plan. "
                f"Awaiting your approval: {proposed.impact_summary}"
            )
        else:
            summary = (
                f"Disruption Recovery Agent checked {realloc.get('affected_count', 0)} affected class(es) in "
                f"{realloc.get('response_time_ms', 0)} ms. No affected entries or clash-free auto-mutation required."
            )
    elif wf == "OPTIMIZE_AND_AUDIT":
        opt = outputs.get("optimization", {})
        if proposed:
            summary = (
                f"Optimization Agent simulated an {opt.get('solver_status')} schedule ({opt.get('entries_count')} sessions, "
                f"0 conflicts, {opt.get('faculty_preference_satisfaction_pct')}% faculty preference satisfaction, "
                f"{opt.get('active_room_utilization_pct')}% active room utilization). "
                f"Click 'Approve & Execute' to save this timetable to PostgreSQL."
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
        status="COMPLETED",
        duration_ms=round((time.perf_counter() - t0) * 1000.0, 2),
        summary=f"Safety verification finished — final agent state: {status}.",
    ))

    return {
        **state,
        "guardrail_checks": checks,
        "steps": steps,
        "proposed_action": proposed,
        "status": status,
        "final_summary": summary,
    }


def _route_after_input_guardrail(state: AgentState) -> str:
    if state["status"] == "BLOCKED_BY_GUARDRAIL":
        return END
    return "planner"


def _build_compiled_graph():
    graph = StateGraph(AgentState)
    graph.add_node("input_guardrail", input_guardrail_node)
    graph.add_node("planner", planner_node)
    graph.add_node("tool_executor", tool_executor_node)
    graph.add_node("verifier_guardrail", verifier_guardrail_node)

    graph.set_entry_point("input_guardrail")
    graph.add_conditional_edges("input_guardrail", _route_after_input_guardrail, {"planner": "planner", END: END})
    graph.add_edge("planner", "tool_executor")
    graph.add_edge("tool_executor", "verifier_guardrail")
    graph.add_edge("verifier_guardrail", END)
    return graph.compile()


COMPILED_AGENT_GRAPH = _build_compiled_graph()


def run_agent_workflow(req: AgentExecuteRequest) -> AgentExecuteResponse:
    t0 = time.perf_counter()
    run_id = f"AGT-{uuid.uuid4().hex[:8].upper()}"

    initial_state: AgentState = {
        "run_id": run_id,
        "request": req,
        "workflow_type": "AUTO",
        "plan": [],
        "steps": [],
        "guardrail_checks": [],
        "tool_outputs": {},
        "proposed_action": None,
        "final_summary": "",
        "status": "RUNNING",
        "blocked_reason": None,
    }

    final_state = COMPILED_AGENT_GRAPH.invoke(initial_state)
    total_ms = round((time.perf_counter() - t0) * 1000.0, 2)

    exec_report = {
        k: v for k, v in final_state["tool_outputs"].items()
        if k != "_targets"
    }
    # Strip raw entry list from report payload to keep response lightweight
    if "optimization" in exec_report and isinstance(exec_report["optimization"], dict):
        exec_report["optimization"] = {
            k: v for k, v in exec_report["optimization"].items() if k != "entries"
        }

    return AgentExecuteResponse(
        run_id=run_id,
        workflow_type=final_state["workflow_type"],
        status=final_state["status"],
        total_duration_ms=total_ms,
        plan=final_state["plan"],
        steps=final_state["steps"],
        guardrail_checks=final_state["guardrail_checks"],
        final_summary=final_state["final_summary"],
        executive_report=exec_report,
        proposed_action=final_state["proposed_action"],
    )


def get_agent_capabilities() -> Dict[str, Any]:
    return {
        "framework": "LangGraph StateGraph (v0.2.60)",
        "nodes": ["input_guardrail", "planner", "tool_executor", "verifier_guardrail"],
        "max_step_budget": MAX_AGENT_STEPS,
        "human_in_the_loop_enforced": True,
        "tools": TOOL_REGISTRY_DOCS,
    }

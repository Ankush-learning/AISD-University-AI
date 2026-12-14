from fastapi import FastAPI
from typing import List
from pydantic import BaseModel

from .models import (
    ScheduleRequest,
    ScheduleResponse,
    ScheduledEntryOutput,
    ReallocationRequest,
    ReallocationResponse,
)
from .solver import solve_timetable
from .validator import validate_schedule
from .reallocator import recommend_reallocations
from .agent_graph import (
    AgentExecuteRequest,
    AgentExecuteResponse,
    run_agent_workflow,
    get_agent_capabilities,
)
from benchmarks.run_benchmark import run_full_benchmark

app = FastAPI(
    title="AI University Course Scheduling, Dynamic Reallocation & Agentic AI Engine",
    version="3.0.0",
    description="OR-Tools CP-SAT Optimization, Dynamic Reallocation (<10s), LangGraph Agentic Orchestration with HITL Guardrails & Multi-Department Benchmarking",
)


class ValidatePayload(BaseModel):
    request: ScheduleRequest
    entries: List[ScheduledEntryOutput]


@app.get("/health")
def health():
    return {"status": "UP", "engine": "Google OR-Tools CP-SAT + LangGraph Agentic AI v3"}


@app.post("/api/v1/schedule", response_model=ScheduleResponse)
def generate_schedule(payload: ScheduleRequest):
    return solve_timetable(payload)


@app.post("/api/v1/validate")
def validate_existing(payload: ValidatePayload):
    conflicts = validate_schedule(payload.request, payload.entries)
    return {
        "valid": len(conflicts) == 0,
        "conflict_count": len(conflicts),
        "conflicts": conflicts,
    }


@app.post("/api/v1/reallocate", response_model=ReallocationResponse)
def dynamic_reallocate(payload: ReallocationRequest):
    return recommend_reallocations(payload)


@app.get("/api/v1/agent/capabilities")
def agent_capabilities():
    return get_agent_capabilities()


@app.post("/api/v1/agent/execute", response_model=AgentExecuteResponse)
def execute_agent(payload: AgentExecuteRequest):
    return run_agent_workflow(payload)


@app.get("/api/v1/benchmark")
def run_benchmark_endpoint():
    return run_full_benchmark()

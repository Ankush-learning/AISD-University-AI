package com.university.timetable_system.service.strategy;

import com.university.timetable_system.dto.SchedulerDtos.ScheduleEngineRequest;
import com.university.timetable_system.dto.SchedulerDtos.ScheduleEngineResponse;

public interface SchedulingStrategy {
    ScheduleEngineResponse solve(ScheduleEngineRequest request);
}

package com.university.timetable_system.exception;

import java.util.List;
import java.util.Map;

public class SchedulingException extends RuntimeException {
    private final Map<String, Object> details;

    public SchedulingException(String message, Map<String, Object> details) {
        super(message);
        this.details = details;
    }

    public Map<String, Object> getDetails() {
        return details;
    }
}

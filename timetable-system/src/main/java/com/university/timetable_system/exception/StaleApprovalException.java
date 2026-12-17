package com.university.timetable_system.exception;

import lombok.Getter;

import java.util.Map;

@Getter
public class StaleApprovalException extends RuntimeException {
    private final Map<String, Object> details;

    public StaleApprovalException(String message, Map<String, Object> details) {
        super(message);
        this.details = details;
    }
}

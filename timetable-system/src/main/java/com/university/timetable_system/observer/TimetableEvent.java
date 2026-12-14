package com.university.timetable_system.observer;

import com.university.timetable_system.entity.Timetable;
import lombok.Getter;
import org.springframework.context.ApplicationEvent;

@Getter
public class TimetableEvent extends ApplicationEvent {
    private final Timetable timetable;
    private final String eventType; // GENERATED, APPROVED, REJECTED, PUBLISHED, CONFLICT_REPORTED
    private final String details;

    public TimetableEvent(Object source, Timetable timetable, String eventType, String details) {
        super(source);
        this.timetable = timetable;
        this.eventType = eventType;
        this.details = details;
    }
}

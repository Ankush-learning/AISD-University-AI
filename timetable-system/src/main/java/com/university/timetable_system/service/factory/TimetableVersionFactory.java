package com.university.timetable_system.service.factory;

import com.university.timetable_system.entity.Timetable;
import com.university.timetable_system.entity.TimetableVersion;
import com.university.timetable_system.entity.User;
import org.springframework.stereotype.Component;

@Component
public class TimetableVersionFactory {
    public TimetableVersion createSnapshot(Timetable timetable, int nextVersion, String summary, User actor) {
        return TimetableVersion.builder()
                .timetable(timetable)
                .versionNumber(nextVersion)
                .statusAtSnapshot(timetable.getStatus())
                .objectiveScore(timetable.getObjectiveScore())
                .changeSummary(summary)
                .createdBy(actor)
                .build();
    }
}

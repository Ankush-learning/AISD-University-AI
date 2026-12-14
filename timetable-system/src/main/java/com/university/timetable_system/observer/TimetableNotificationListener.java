package com.university.timetable_system.observer;

import com.university.timetable_system.entity.Notification;
import com.university.timetable_system.entity.Timetable;
import com.university.timetable_system.entity.User;
import com.university.timetable_system.repository.NotificationRepository;
import com.university.timetable_system.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

@Component
@RequiredArgsConstructor
public class TimetableNotificationListener {

    private final NotificationRepository notificationRepository;
    private final UserRepository userRepository;

    @EventListener
    public void onTimetableEvent(TimetableEvent event) {
        Timetable tt = event.getTimetable();
        List<User> recipients = new ArrayList<>();

        switch (event.getEventType()) {
            case "GENERATED" -> recipients.addAll(
                    userRepository.findByDepartment_IdAndRole_Name(tt.getDepartment().getId(), "HOD"));
            case "APPROVED", "REJECTED", "CONFLICT_REPORTED" -> recipients.addAll(
                    userRepository.findByRole_Name("ADMIN"));
            case "PUBLISHED" -> {
                recipients.addAll(userRepository.findByDepartment_IdAndRole_Name(tt.getDepartment().getId(), "FACULTY"));
                recipients.addAll(userRepository.findByDepartment_IdAndRole_Name(tt.getDepartment().getId(), "STUDENT"));
            }
            default -> { }
        }

        for (User recipient : recipients) {
            notificationRepository.save(Notification.builder()
                    .recipient(recipient)
                    .title("Timetable " + event.getEventType() + ": " + tt.getName())
                    .message(event.getDetails())
                    .notificationType(event.getEventType())
                    .referenceId(tt.getId())
                    .build());
        }
    }
}

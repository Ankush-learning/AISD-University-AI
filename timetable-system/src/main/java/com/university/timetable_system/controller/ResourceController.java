package com.university.timetable_system.controller;

import com.university.timetable_system.entity.*;
import com.university.timetable_system.exception.ResourceNotFoundException;
import com.university.timetable_system.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class ResourceController {

    private final RoomRepository roomRepository;
    private final RoomFeatureRepository roomFeatureRepository;
    private final TimeSlotRepository timeSlotRepository;
    private final SchedulingConstraintRepository constraintRepository;
    private final NotificationRepository notificationRepository;
    private final UserRepository userRepository;

    // --- Rooms ---
    @GetMapping("/rooms")
    public List<Room> getRooms() { return roomRepository.findAll(); }

    @PostMapping("/rooms")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    @SuppressWarnings("unchecked")
    public Room createRoom(@RequestBody Map<String, Object> body) {
        Set<RoomFeature> feats = new HashSet<>();
        if (body.get("featureIds") instanceof List<?> ids) {
            for (Object idObj : ids) {
                roomFeatureRepository.findById(Long.valueOf(idObj.toString())).ifPresent(feats::add);
            }
        }
        return roomRepository.save(Room.builder()
                .roomNumber(body.get("roomNumber").toString())
                .name(body.get("name").toString())
                .building(body.get("building").toString())
                .floor(Integer.valueOf(body.getOrDefault("floor", 1).toString()))
                .capacity(Integer.valueOf(body.get("capacity").toString()))
                .roomType(body.getOrDefault("roomType", "CLASSROOM").toString())
                .isAvailable(Boolean.valueOf(body.getOrDefault("isAvailable", true).toString()))
                .features(feats)
                .build());
    }

    @DeleteMapping("/rooms/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('ADMIN')")
    public void deleteRoom(@PathVariable Long id) { roomRepository.deleteById(id); }

    @GetMapping("/room-features")
    public List<RoomFeature> getRoomFeatures() { return roomFeatureRepository.findAll(); }

    // --- Time Slots ---
    @GetMapping("/time-slots")
    public List<TimeSlot> getTimeSlots() {
        return timeSlotRepository.findAllByOrderByDayOfWeekAscSlotIndexAsc();
    }

    @PostMapping("/time-slots")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public TimeSlot createTimeSlot(@RequestBody TimeSlot slot) { return timeSlotRepository.save(slot); }

    @DeleteMapping("/time-slots/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('ADMIN')")
    public void deleteTimeSlot(@PathVariable Long id) { timeSlotRepository.deleteById(id); }

    // --- Scheduling Constraints ---
    @GetMapping("/constraints")
    public List<SchedulingConstraint> getConstraints() { return constraintRepository.findAll(); }

    @PutMapping("/constraints/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public SchedulingConstraint updateConstraint(@PathVariable Long id, @RequestBody SchedulingConstraint req) {
        SchedulingConstraint c = constraintRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Constraint not found"));
        c.setWeight(req.getWeight());
        c.setIsEnabled(req.getIsEnabled());
        return constraintRepository.save(c);
    }

    // --- Notifications ---
    @GetMapping("/notifications")
    public List<Notification> getMyNotifications(Authentication auth) {
        User user = userRepository.findByEmail(auth.getName())
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        return notificationRepository.findByRecipient_IdOrderByCreatedAtDesc(user.getId());
    }

    @PatchMapping("/notifications/{id}/read")
    public Notification markRead(@PathVariable Long id) {
        Notification n = notificationRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Notification not found"));
        n.setIsRead(true);
        return notificationRepository.save(n);
    }
}

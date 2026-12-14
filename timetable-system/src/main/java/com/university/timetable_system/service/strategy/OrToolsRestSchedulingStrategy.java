package com.university.timetable_system.service.strategy;

import com.university.timetable_system.dto.SchedulerDtos.ScheduleEngineRequest;
import com.university.timetable_system.dto.SchedulerDtos.ScheduleEngineResponse;
import com.university.timetable_system.exception.SchedulingException;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.Map;

@Service
@RequiredArgsConstructor
public class OrToolsRestSchedulingStrategy implements SchedulingStrategy {

    private final RestTemplate restTemplate;

    @Value("${app.scheduler.base-url}")
    private String schedulerBaseUrl;

    @Override
    public ScheduleEngineResponse solve(ScheduleEngineRequest request) {
        String url = schedulerBaseUrl + "/api/v1/schedule";
        try {
            ResponseEntity<ScheduleEngineResponse> response =
                    restTemplate.postForEntity(url, request, ScheduleEngineResponse.class);
            if (response.getBody() == null) {
                throw new SchedulingException("Empty response from OR-Tools scheduling engine", Map.of("url", url));
            }
            return response.getBody();
        } catch (SchedulingException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new SchedulingException(
                    "Failed to communicate with Python OR-Tools scheduling service at " + url + ": " + ex.getMessage(),
                    Map.of("url", url, "cause", ex.getClass().getSimpleName())
            );
        }
    }
}

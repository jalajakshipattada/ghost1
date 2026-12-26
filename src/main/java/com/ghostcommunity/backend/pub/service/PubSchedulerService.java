package com.ghostcommunity.backend.pub.service;

import com.ghostcommunity.backend.model.College;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.pub.config.PubScheduleConfig;
import com.ghostcommunity.backend.pub.model.PubNotifyWaitlist;
import com.ghostcommunity.backend.pub.payload.PubPayloads.PubStatusDto;
import com.ghostcommunity.backend.pub.repository.PubNotifyWaitlistRepository;
import com.ghostcommunity.backend.repository.CollegeRepository;
import com.ghostcommunity.backend.repository.UserRepository;
import com.ghostcommunity.backend.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Orchestrates hourly 15-minute Ghost Pub openings (:00 -> :15),
 * Peak Campus push notifications (1:00 PM, 6:00 PM, 9:00 PM IST),
 * and one-time "Notify Me" waitlist alerts without mixing colleges.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PubSchedulerService {

    private final PubRoomEngine roomEngine;
    private final CollegeRepository collegeRepository;
    private final UserRepository userRepository;
    private final PubNotifyWaitlistRepository waitlistRepository;
    private final NotificationService notificationService;
    private final Clock pubClock;

    @Scheduled(cron = "0 0 * * * *", zone = "Asia/Kolkata")
    @Transactional
    public void onHourlyOpen() {
        ZonedDateTime now = ZonedDateTime.now(pubClock);
        boolean isPeakHour = PubScheduleConfig.PEAK_PUSH_HOURS.contains(now.getHour());

        Set<Long> collegeIds = new LinkedHashSet<>(roomEngine.getTrackedCollegeIds());
        for (College college : collegeRepository.findAll()) {
            if (college != null && college.getId() != null) {
                collegeIds.add(college.getId());
            }
        }

        for (Long collegeId : collegeIds) {
            PubStatusDto status = roomEngine.getStatus(collegeId, false);
            roomEngine.broadcastRoomStatus(collegeId, status);

            List<PubNotifyWaitlist> waitingEntries = waitlistRepository.findByCollegeId(collegeId);
            List<User> recipients;

            if (isPeakHour) {
                // During peak campus windows, alert active students in this college via FCM push only
                recipients = userRepository.findAllActiveInCollege(collegeId);
            } else if (!waitingEntries.isEmpty()) {
                // Off-peak hours: alert only students who explicitly tapped "Notify Me"
                Set<Long> waitUserIds = waitingEntries.stream()
                        .map(PubNotifyWaitlist::getUserId)
                        .collect(Collectors.toSet());
                recipients = userRepository.findAllById(waitUserIds).stream()
                        .filter(u -> u.getCollege() != null && collegeId.equals(u.getCollege().getId()))
                        .toList();
            } else {
                recipients = List.of();
            }

            if (!recipients.isEmpty()) {
                Map<String, String> fcmData = new HashMap<>();
                fcmData.put("type", "PUB_OPEN");
                fcmData.put("collegeId", String.valueOf(collegeId));
                fcmData.put("targetId", String.valueOf(collegeId));
                notificationService.deliverPushOnly(
                        recipients,
                        "PUB_OPEN",
                        "Ghost Pub is OPEN!",
                        "First 20 spots live for 15 mins — join your campus pub now!",
                        String.valueOf(collegeId),
                        fcmData
                );
            }

            if (!waitingEntries.isEmpty()) {
                waitlistRepository.deleteAllInBatch(waitingEntries);
            }
        }
        log.info("[Pub] Opened hourly 15m Ghost Pub window for {} colleges (peakHour={})", collegeIds.size(), isPeakHour);
    }

    @Scheduled(cron = "0 14 * * * *", zone = "Asia/Kolkata")
    public void onLastCall() {
        // TEMP TEST BYPASS: keep Ghost Pub open for testing anytime.
        // roomEngine.broadcastLastCallForOpenRooms();
    }

    @Scheduled(cron = "0 15 * * * *", zone = "Asia/Kolkata")
    public void onHourlyClose() {
        // TEMP TEST BYPASS: keep Ghost Pub open for testing anytime.
        // roomEngine.closeAllRoomsAndNotify();
    }

    @Scheduled(fixedRate = 100)
    public void tickRoomSnapshots() {
        roomEngine.broadcastDirtyRoomSnapshots();
    }
}

package com.ghostcommunity.backend.pub.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;
import java.util.Set;

/**
 * Central schedule and capacity configuration for per-college Ghost Pub rooms.
 */
@Configuration
public class PubScheduleConfig {

    public static final ZoneId PUB_ZONE = ZoneId.of("Asia/Kolkata");
    public static final int MAX_CAPACITY = 20;
    public static final int OPEN_DURATION_MINUTES = 15;
    public static final int LAST_CALL_MINUTE = 14;
    /** Peak campus hours (1:00 PM, 6:00 PM, 9:00 PM IST) that trigger college-wide FCM alerts. */
    public static final Set<Integer> PEAK_PUSH_HOURS = Set.of(13, 18, 21);

    @Bean
    public Clock pubClock() {
        return Clock.system(PUB_ZONE);
    }
}

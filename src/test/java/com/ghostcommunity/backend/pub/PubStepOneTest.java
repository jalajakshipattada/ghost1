package com.ghostcommunity.backend.pub;

import com.ghostcommunity.backend.model.College;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.pub.config.PubScheduleConfig;
import com.ghostcommunity.backend.pub.model.PubAvatarProfile;
import com.ghostcommunity.backend.pub.model.PubNotifyWaitlist;
import com.ghostcommunity.backend.pub.payload.PubPayloads.*;
import com.ghostcommunity.backend.pub.repository.PubAvatarProfileRepository;
import com.ghostcommunity.backend.pub.repository.PubNotifyWaitlistRepository;
import com.ghostcommunity.backend.pub.service.PubRoomEngine;
import com.ghostcommunity.backend.pub.service.PubSchedulerService;
import com.ghostcommunity.backend.repository.CollegeRepository;
import com.ghostcommunity.backend.repository.UserRepository;
import com.ghostcommunity.backend.service.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PubStepOneTest {

    @Mock
    private PubAvatarProfileRepository avatarRepository;

    @Mock
    private PubNotifyWaitlistRepository waitlistRepository;

    @Mock
    private CollegeRepository collegeRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private NotificationService notificationService;

    @Mock
    private SimpMessagingTemplate messagingTemplate;

    private College collegeA;
    private College collegeB;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        collegeA = College.builder().id(101L).name("Apex Tech").build();
        collegeB = College.builder().id(202L).name("Nova Engineering").build();
        when(avatarRepository.findById(anyLong())).thenReturn(Optional.empty());
        when(avatarRepository.save(any(PubAvatarProfile.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private Clock fixedClockAt(int hour, int minute) {
        ZonedDateTime zdt = ZonedDateTime.of(2026, 12, 25, hour, minute, 0, 0, PubScheduleConfig.PUB_ZONE);
        return Clock.fixed(zdt.toInstant(), PubScheduleConfig.PUB_ZONE);
    }

    private User student(long id, College college, String realName, String ghostName) {
        return User.builder()
                .id(id)
                .email("private" + id + "@campus.edu")
                .realName(realName)
                .ghostName(ghostName)
                .college(college)
                .passwordHash("hash")
                .termsAccepted(true)
                .build();
    }

    @Test
    void testTwentyCapAndEarlyExitReEntry() {
        PubRoomEngine engine = new PubRoomEngine(avatarRepository, messagingTemplate, fixedClockAt(18, 6));

        // First 20 students join successfully
        for (int i = 1; i <= 20; i++) {
            PubJoinResultDto res = engine.tryJoin(student(i, collegeA, "Real Student " + i, "Shadow" + i));
            assertTrue(res.isAllowed(), "Student " + i + " should be allowed");
            assertEquals("JOINED", res.getReason());
            assertEquals(i, res.getStatus().getActiveCount());
        }

        // 21st student gets FULL rejection with countdown
        PubJoinResultDto res21 = engine.tryJoin(student(21, collegeA, "Real 21", "Shadow21"));
        assertFalse(res21.isAllowed());
        assertEquals("FULL", res21.getReason());
        assertTrue(res21.getStatus().isFull());
        assertEquals(20, res21.getStatus().getActiveCount());
        assertTrue(res21.getStatus().getSecondsUntilNextOpen() > 0);

        // Student #14 leaves early -> drops 20 to 19 -> 21st student enters immediately
        PubStatusDto afterLeave = engine.leaveRoom(collegeA.getId(), 14L);
        assertEquals(19, afterLeave.getActiveCount());
        assertEquals("OPEN", afterLeave.getState());
        assertFalse(afterLeave.isFull());

        PubJoinResultDto retry21 = engine.tryJoin(student(21, collegeA, "Real 21", "Shadow21"));
        assertTrue(retry21.isAllowed());
        assertEquals("JOINED", retry21.getReason());
        assertEquals(20, retry21.getStatus().getActiveCount());
    }

    @Test
    void testAtomicConcurrencyExactlyTwentySucceed() throws Exception {
        PubRoomEngine engine = new PubRoomEngine(avatarRepository, messagingTemplate, fixedClockAt(13, 2));
        int totalThreads = 30;
        ExecutorService pool = Executors.newFixedThreadPool(totalThreads);
        CountDownLatch startGate = new CountDownLatch(1);
        AtomicInteger joined = new AtomicInteger(0);
        AtomicInteger full = new AtomicInteger(0);

        List<Future<?>> futures = new ArrayList<>();
        for (int i = 1; i <= totalThreads; i++) {
            final long uid = i;
            futures.add(pool.submit(() -> {
                try {
                    startGate.await();
                    PubJoinResultDto res = engine.tryJoin(student(uid, collegeA, "Real " + uid, "Ghost" + uid));
                    if (res.isAllowed()) joined.incrementAndGet();
                    else if ("FULL".equals(res.getReason())) full.incrementAndGet();
                } catch (InterruptedException ignored) {}
            }));
        }
        startGate.countDown();
        for (Future<?> f : futures) {
            f.get(5, TimeUnit.SECONDS);
        }
        pool.shutdown();

        assertEquals(20, joined.get());
        assertEquals(10, full.get());
        assertEquals(20, engine.getStatus(collegeA.getId(), false).getActiveCount());
    }

    @Test
    void testStrictPerCollegeIsolation() {
        PubRoomEngine engine = new PubRoomEngine(avatarRepository, messagingTemplate, fixedClockAt(21, 5));

        for (int i = 1; i <= 20; i++) {
            assertTrue(engine.tryJoin(student(i, collegeA, "A Real " + i, "Alpha" + i)).isAllowed());
        }
        assertEquals("FULL", engine.getStatus(collegeA.getId(), false).getState());

        // College B remains completely separate and OPEN (0/20)
        PubStatusDto statusB = engine.getStatus(collegeB.getId(), false);
        assertEquals("OPEN", statusB.getState());
        assertEquals(0, statusB.getActiveCount());

        PubJoinResultDto joinB = engine.tryJoin(student(500L, collegeB, "B Real", "BetaOne"));
        assertTrue(joinB.isAllowed());
        assertEquals(1, joinB.getPlayers().size());
        assertEquals("BetaOne", joinB.getPlayers().get(0).getGhostName());
    }

    @Test
    void testHourly15MinWindowAndLastCall() {
        // Minute :14 -> Open + Last Call
        PubRoomEngine lastCallEngine = new PubRoomEngine(avatarRepository, messagingTemplate, fixedClockAt(18, 14));
        PubStatusDto lcStatus = lastCallEngine.getStatus(collegeA.getId(), false);
        assertTrue(lcStatus.isOpen());
        assertTrue(lcStatus.isLastCall());
        assertEquals(60L, lcStatus.getSecondsUntilClose());

        // Minute :15 -> Closed until next hour (45m = 2700s)
        PubRoomEngine closedEngine = new PubRoomEngine(avatarRepository, messagingTemplate, fixedClockAt(18, 15));
        PubStatusDto closedStatus = closedEngine.getStatus(collegeA.getId(), false);
        assertFalse(closedStatus.isOpen());
        assertEquals("CLOSED", closedStatus.getState());
        assertEquals(0L, closedStatus.getSecondsUntilClose());
        assertEquals(2700L, closedStatus.getSecondsUntilNextOpen());

        PubJoinResultDto denied = closedEngine.tryJoin(student(1L, collegeA, "Real", "ShadowFox"));
        assertFalse(denied.isAllowed());
        assertEquals("CLOSED", denied.getReason());
    }

    @Test
    void testGhostNameOnlyNeverLeaksRealNameOrEmail() {
        PubRoomEngine engine = new PubRoomEngine(avatarRepository, messagingTemplate, fixedClockAt(13, 1));
        User u1 = student(77L, collegeA, "Secret Real Person", "MidnightFox");
        User u2 = student(88L, collegeA, "Hidden Name", "   "); // Missing ghostName -> safe fallback

        PubJoinResultDto res1 = engine.tryJoin(u1);
        PubJoinResultDto res2 = engine.tryJoin(u2);

        assertEquals("MidnightFox", res1.getMyGhostName());
        assertEquals("Ghost#1088", res2.getMyGhostName());

        for (PubPlayerSummaryDto p : res2.getPlayers()) {
            assertNotEquals("Secret Real Person", p.getGhostName());
            assertNotEquals("Hidden Name", p.getGhostName());
            assertFalse(p.getGhostName().contains("@campus.edu"));
            assertFalse(p.getPlayerKey().contains("Secret"));
        }
    }

    @Test
    void testPeakHourPushesAllActiveWhileOffPeakPushesOnlyWaitlist() {
        User u1 = student(1L, collegeA, "R1", "G1");
        User u2 = student(2L, collegeA, "R2", "G2");
        when(collegeRepository.findAll()).thenReturn(List.of(collegeA));

        // Peak hour (13:00 = 1 PM) pushes college active users
        PubRoomEngine peakEngine = new PubRoomEngine(avatarRepository, messagingTemplate, fixedClockAt(13, 0));
        PubSchedulerService peakScheduler = new PubSchedulerService(
                peakEngine, collegeRepository, userRepository, waitlistRepository, notificationService, fixedClockAt(13, 0));
        when(userRepository.findAllActiveInCollege(collegeA.getId())).thenReturn(List.of(u1, u2));
        when(waitlistRepository.findByCollegeId(collegeA.getId())).thenReturn(List.of());

        peakScheduler.onHourlyOpen();
        verify(notificationService, times(1)).deliverPushOnly(
                argThat(list -> list.size() == 2), eq("PUB_OPEN"), anyString(), anyString(), eq("101"), anyMap());

        reset(notificationService);

        // Off-peak hour (15:00 = 3 PM) notifies only waitlist user (u2) and clears waitlist
        PubNotifyWaitlist w2 = PubNotifyWaitlist.builder().id(9L).collegeId(collegeA.getId()).userId(2L).build();
        when(waitlistRepository.findByCollegeId(collegeA.getId())).thenReturn(List.of(w2));
        when(userRepository.findAllById(Set.of(2L))).thenReturn(List.of(u2));

        PubRoomEngine offPeakEngine = new PubRoomEngine(avatarRepository, messagingTemplate, fixedClockAt(15, 0));
        PubSchedulerService offPeakScheduler = new PubSchedulerService(
                offPeakEngine, collegeRepository, userRepository, waitlistRepository, notificationService, fixedClockAt(15, 0));

        offPeakScheduler.onHourlyOpen();
        verify(notificationService, times(1)).deliverPushOnly(
                argThat(list -> list.size() == 1 && list.get(0).getId().equals(2L)),
                eq("PUB_OPEN"), anyString(), anyString(), eq("101"), anyMap());
        verify(waitlistRepository, times(1)).deleteAllInBatch(List.of(w2));
    }

    @Test
    void testMovementClampingAndSnapshotBroadcastUsesGhostNameOnly() {
        PubRoomEngine engine = new PubRoomEngine(avatarRepository, messagingTemplate, fixedClockAt(18, 3));
        User u1 = student(55L, collegeA, "Hidden Real Name", "CyberFox");
        engine.tryJoin(u1);

        // Attempt out-of-bounds move and invalid animState
        engine.updatePlayerMovement(collegeA.getId(), 55L, PubMoveDto.builder()
                .x(99.5).z(-80.0).yaw(1.57).animState("hacked_anim").build());

        engine.broadcastDirtyRoomSnapshots();

        verify(messagingTemplate, atLeastOnce()).convertAndSend(
                eq("/topic/pub/" + collegeA.getId() + "/state"),
                argThat((Object payload) -> {
                    if (!(payload instanceof PubRoomSnapshotDto snap)) return false;
                    if (snap.getPlayers().size() != 1) return false;
                    PubPlayerSummaryDto p = snap.getPlayers().get(0);
                    return "CyberFox".equals(p.getGhostName())
                            && p.getX() == 17.5
                            && p.getZ() == -11.5
                            && "idle".equals(p.getAnimState());
                })
        );
    }
}

package com.ghostcommunity.backend.pub;

import com.ghostcommunity.backend.model.College;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.pub.config.PubScheduleConfig;
import com.ghostcommunity.backend.pub.model.PubAvatarProfile;
import com.ghostcommunity.backend.pub.payload.PubPayloads.*;
import com.ghostcommunity.backend.pub.repository.PubAvatarProfileRepository;
import com.ghostcommunity.backend.pub.service.ProximityClusterService;
import com.ghostcommunity.backend.pub.service.PubRoomEngine;
import com.ghostcommunity.backend.repository.BlockRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PubProximityChatTest {

    @Mock
    private PubAvatarProfileRepository avatarRepository;

    @Mock
    private BlockRepository blockRepository;

    @Mock
    private SimpMessagingTemplate messagingTemplate;

    private College college;
    private MutableClock clock;
    private PubRoomEngine engine;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        college = College.builder().id(101L).name("Apex Tech").build();
        ZonedDateTime start = ZonedDateTime.of(2026, 12, 25, 18, 5, 0, 0, PubScheduleConfig.PUB_ZONE);
        clock = new MutableClock(start.toInstant(), PubScheduleConfig.PUB_ZONE);

        when(avatarRepository.findById(anyLong())).thenReturn(Optional.empty());
        when(avatarRepository.save(any(PubAvatarProfile.class))).thenAnswer(inv -> inv.getArgument(0));
        when(blockRepository.findBlockedIdsByBlockerId(anyLong())).thenReturn(List.of());

        engine = new PubRoomEngine(avatarRepository, messagingTemplate, clock, new ProximityClusterService(), blockRepository);
    }

    private User student(long id, String realName, String ghostName) {
        return User.builder()
                .id(id)
                .email("user" + id + "@campus.edu")
                .realName(realName)
                .ghostName(ghostName)
                .college(college)
                .passwordHash("hash")
                .termsAccepted(true)
                .build();
    }

    @Test
    void testTwoGroupsStayIsolatedAndThirdPersonAutoJoinsExistingCluster() {
        User u1 = student(1L, "Real One", "ShadowFox");
        User u2 = student(2L, "Real Two", "NeonOwl");
        User u3 = student(3L, "Real Three", "PixelCat");
        User u4 = student(4L, "Real Four", "CyberWolf");
        User u5 = student(5L, "Real Five", "VelvetJay");

        for (User u : List.of(u1, u2, u3, u4, u5)) {
            engine.tryJoin(u);
        }

        // Group A: u1 & u2 close on left side (-5.0, 2.0)
        engine.updatePlayerMovement(101L, 1L, PubMoveDto.builder().x(-5.0).z(2.0).animState("idle").build());
        engine.updatePlayerMovement(101L, 2L, PubMoveDto.builder().x(-4.1).z(2.0).animState("idle").build());
        // Group B: u3 & u4 close on opposite side (6.0, -4.0)
        engine.updatePlayerMovement(101L, 3L, PubMoveDto.builder().x(6.0).z(-4.0).animState("idle").build());
        engine.updatePlayerMovement(101L, 4L, PubMoveDto.builder().x(6.8).z(-4.0).animState("idle").build());
        // u5 far away in center
        engine.updatePlayerMovement(101L, 5L, PubMoveDto.builder().x(0.0).z(0.0).animState("idle").build());

        engine.broadcastDirtyRoomSnapshots();
        reset(messagingTemplate);

        // u1 sends message -> only u1 and u2 receive it (never u3, u4, u5!)
        assertTrue(engine.sendProximityChat(101L, 1L, new PubChatSendDto("Hey NeonOwl!")));

        verify(messagingTemplate, times(1)).convertAndSendToUser(eq("user1@campus.edu"), eq("/queue/pub/chat"), any(PubChatMessageDto.class));
        verify(messagingTemplate, times(1)).convertAndSendToUser(eq("user2@campus.edu"), eq("/queue/pub/chat"), any(PubChatMessageDto.class));
        verify(messagingTemplate, never()).convertAndSendToUser(eq("user3@campus.edu"), eq("/queue/pub/chat"), any());
        verify(messagingTemplate, never()).convertAndSendToUser(eq("user4@campus.edu"), eq("/queue/pub/chat"), any());
        verify(messagingTemplate, never()).convertAndSendToUser(eq("user5@campus.edu"), eq("/queue/pub/chat"), any());

        ArgumentCaptor<PubChatMessageDto> msgCap = ArgumentCaptor.forClass(PubChatMessageDto.class);
        verify(messagingTemplate).convertAndSendToUser(eq("user2@campus.edu"), eq("/queue/pub/chat"), msgCap.capture());
        String initialClusterId = msgCap.getValue().getClusterId();
        assertEquals("ShadowFox", msgCap.getValue().getSenderGhostName());
        assertFalse(msgCap.getValue().getSenderGhostName().contains("Real One"));

        // Now u5 walks within ~2ft (0.9m) of u2 -> auto-joins SAME clusterId!
        reset(messagingTemplate);
        engine.updatePlayerMovement(101L, 5L, PubMoveDto.builder().x(-3.3).z(2.0).animState("walk").build());
        engine.broadcastDirtyRoomSnapshots();

        // u5 received ACTIVE proximity update naming both peers (Ghost Names only!)
        ArgumentCaptor<PubProximityStateDto> proxCap = ArgumentCaptor.forClass(PubProximityStateDto.class);
        verify(messagingTemplate).convertAndSendToUser(eq("user5@campus.edu"), eq("/queue/pub/proximity"), proxCap.capture());
        assertEquals("ACTIVE", proxCap.getValue().getStatus());
        assertEquals(initialClusterId, proxCap.getValue().getClusterId());
        assertEquals(3, proxCap.getValue().getMemberCount());
        assertTrue(proxCap.getValue().getPeerGhostNames().containsAll(List.of("ShadowFox", "NeonOwl")));

        // u2 chats -> u1, u2, and u5 all receive; u3 & u4 still isolated!
        reset(messagingTemplate);
        assertTrue(engine.sendProximityChat(101L, 2L, new PubChatSendDto("Welcome VelvetJay!")));
        verify(messagingTemplate).convertAndSendToUser(eq("user1@campus.edu"), eq("/queue/pub/chat"), any());
        verify(messagingTemplate).convertAndSendToUser(eq("user2@campus.edu"), eq("/queue/pub/chat"), any());
        verify(messagingTemplate).convertAndSendToUser(eq("user5@campus.edu"), eq("/queue/pub/chat"), any());
        verify(messagingTemplate, never()).convertAndSendToUser(eq("user3@campus.edu"), eq("/queue/pub/chat"), any());
    }

    @Test
    void testHysteresisAndTenSecondGracePeriodOnWalkAway() {
        User u1 = student(1L, "R1", "ShadowFox");
        User u2 = student(2L, "R2", "NeonOwl");
        engine.tryJoin(u1);
        engine.tryJoin(u2);

        engine.updatePlayerMovement(101L, 1L, PubMoveDto.builder().x(0.0).z(0.0).build());
        engine.updatePlayerMovement(101L, 2L, PubMoveDto.builder().x(1.0).z(0.0).build());
        engine.broadcastDirtyRoomSnapshots();
        reset(messagingTemplate);

        // Step slightly back to 1.9m (inside 2.25m exit hysteresis) -> stays ACTIVE
        engine.updatePlayerMovement(101L, 1L, PubMoveDto.builder().x(-0.9).z(0.0).build());
        engine.broadcastDirtyRoomSnapshots();
        assertTrue(engine.sendProximityChat(101L, 1L, new PubChatSendDto("Still in hysteresis!")));

        // Walk clearly away (> 2.25m) -> enters 10s GRACE period & blocks new sends
        reset(messagingTemplate);
        engine.updatePlayerMovement(101L, 1L, PubMoveDto.builder().x(-4.0).z(0.0).build());
        engine.broadcastDirtyRoomSnapshots();

        ArgumentCaptor<PubProximityStateDto> graceCap = ArgumentCaptor.forClass(PubProximityStateDto.class);
        verify(messagingTemplate).convertAndSendToUser(eq("user1@campus.edu"), eq("/queue/pub/proximity"), graceCap.capture());
        assertEquals("GRACE", graceCap.getValue().getStatus());
        assertEquals(10, graceCap.getValue().getGraceSecondsLeft());
        assertNotNull(graceCap.getValue().getClusterId());

        assertFalse(engine.sendProximityChat(101L, 1L, new PubChatSendDto("Should not send while away")));

        // Advance clock by 11 seconds -> grace expires -> NONE
        reset(messagingTemplate);
        clock.advanceSeconds(11);
        engine.broadcastDirtyRoomSnapshots();
        ArgumentCaptor<PubProximityStateDto> noneCap = ArgumentCaptor.forClass(PubProximityStateDto.class);
        verify(messagingTemplate).convertAndSendToUser(eq("user1@campus.edu"), eq("/queue/pub/proximity"), noneCap.capture());
        assertEquals("NONE", noneCap.getValue().getStatus());
    }

    @Test
    void testBlockedPairNeverJoinsProximityOrReceivesChat() {
        when(blockRepository.findBlockedIdsByBlockerId(1L)).thenReturn(List.of(2L));
        User u1 = student(1L, "R1", "ShadowFox");
        User u2 = student(2L, "R2", "BlockedUser");
        engine.tryJoin(u1);
        engine.tryJoin(u2);

        // Standing only 0.8m apart
        engine.updatePlayerMovement(101L, 1L, PubMoveDto.builder().x(0.0).z(0.0).build());
        engine.updatePlayerMovement(101L, 2L, PubMoveDto.builder().x(0.8).z(0.0).build());
        engine.broadcastDirtyRoomSnapshots();

        verify(messagingTemplate, never()).convertAndSendToUser(
                anyString(), eq("/queue/pub/proximity"),
                argThat((Object p) -> p instanceof PubProximityStateDto dto && "ACTIVE".equals(dto.getStatus()))
        );
        assertFalse(engine.sendProximityChat(101L, 1L, new PubChatSendDto("Blocked check")));
    }

    static class MutableClock extends Clock {
        private Instant instant;
        private final ZoneId zone;

        MutableClock(Instant initial, ZoneId zone) {
            this.instant = initial;
            this.zone = zone;
        }

        void advanceSeconds(long sec) {
            this.instant = this.instant.plusSeconds(sec);
        }

        @Override public ZoneId getZone() { return zone; }
        @Override public Clock withZone(ZoneId zone) { return new MutableClock(instant, zone); }
        @Override public Instant instant() { return instant; }
    }
}

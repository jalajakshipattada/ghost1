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
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PubStepFiveInteractionsTest {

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
    void testFiveSeatTableSaturationStandUpAndIsolatedTableChatRespectsBlocks() {
        // User 1 blocks User 4 before entering the pub
        when(blockRepository.findBlockedIdsByBlockerId(1L)).thenReturn(List.of(4L));

        for (long i = 1; i <= 7; i++) {
            engine.tryJoin(student(i, "Real Student " + i, "Ghost" + i));
        }

        // Users 1..6 walk near Table #1 (5.0, 2.0); User 7 walks near Table #2 (-4.8, 2.4)
        for (long i = 1; i <= 6; i++) {
            engine.updatePlayerMovement(101L, i, PubMoveDto.builder().x(4.6).z(2.4).animState("walk").build());
        }
        engine.updatePlayerMovement(101L, 7L, PubMoveDto.builder().x(-4.5).z(2.4).animState("walk").build());

        // First 5 users sit at Table #1
        for (long i = 1; i <= 5; i++) {
            assertTrue(engine.sitAtTable(101L, i, new PubSitRequestDto(1, null)));
        }

        // 6th user rejected because all 5 seats are occupied
        assertFalse(engine.sitAtTable(101L, 6L, new PubSitRequestDto(1, null)));

        // Standing up frees the seat for user 6
        assertTrue(engine.standUp(101L, 2L));
        assertTrue(engine.sitAtTable(101L, 6L, new PubSitRequestDto(1, null)));

        // User 7 sits at Table #2 (completely separate table)
        assertTrue(engine.sitAtTable(101L, 7L, new PubSitRequestDto(2, null)));

        reset(messagingTemplate);

        assertTrue(engine.sendTableChat(101L, 1L, new PubChatSendDto("Round table secret!")));

        ArgumentCaptor<PubChatMessageDto> msgCap = ArgumentCaptor.forClass(PubChatMessageDto.class);
        verify(messagingTemplate).convertAndSendToUser(eq("user1@campus.edu"), eq("/queue/pub/table-chat"), msgCap.capture());
        verify(messagingTemplate).convertAndSendToUser(eq("user3@campus.edu"), eq("/queue/pub/table-chat"), any(PubChatMessageDto.class));
        verify(messagingTemplate).convertAndSendToUser(eq("user5@campus.edu"), eq("/queue/pub/table-chat"), any(PubChatMessageDto.class));
        verify(messagingTemplate).convertAndSendToUser(eq("user6@campus.edu"), eq("/queue/pub/table-chat"), any(PubChatMessageDto.class));

        // Blocked tablemate (4), unseated user (2), and other-table user (7) must NOT receive Table #1 chat
        verify(messagingTemplate, never()).convertAndSendToUser(eq("user4@campus.edu"), eq("/queue/pub/table-chat"), any());
        verify(messagingTemplate, never()).convertAndSendToUser(eq("user2@campus.edu"), eq("/queue/pub/table-chat"), any());
        verify(messagingTemplate, never()).convertAndSendToUser(eq("user7@campus.edu"), eq("/queue/pub/table-chat"), any());
        verify(messagingTemplate, never()).convertAndSendToUser(anyString(), eq("/queue/pub/chat"), any());

        assertEquals("TABLE", msgCap.getValue().getScope());
        assertEquals(1, msgCap.getValue().getTableId());
        assertEquals("Ghost1", msgCap.getValue().getSenderGhostName());
    }

    @Test
    void testBartenderOrderRangeAndDrinkSync() {
        engine.tryJoin(student(10L, "Real Ten", "MintGhost"));

        // Too far from bar counter
        engine.updatePlayerMovement(101L, 10L, PubMoveDto.builder().x(2.0).z(2.0).animState("idle").build());
        assertFalse(engine.orderDrink(101L, 10L, new PubDrinkRequestDto("mojito")));

        // Walk up to Bar Counter (-7.0, -5.6)
        engine.updatePlayerMovement(101L, 10L, PubMoveDto.builder().x(-6.2).z(-4.0).animState("idle").build());
        reset(messagingTemplate);
        assertTrue(engine.orderDrink(101L, 10L, new PubDrinkRequestDto("ghost_fizz")));

        ArgumentCaptor<Map<String, Object>> eventCap = ArgumentCaptor.forClass(Map.class);
        verify(messagingTemplate).convertAndSend(eq("/topic/pub/101/events"), (Object) eventCap.capture());
        assertEquals("DRINK_SERVED", eventCap.getValue().get("type"));
        assertEquals("MintGhost", eventCap.getValue().get("ghostName"));
        assertEquals("ghost_fizz", eventCap.getValue().get("drinkId"));
        assertFalse(eventCap.getValue().toString().contains("Real Ten"));
        assertFalse(eventCap.getValue().toString().contains("campus.edu"));
    }

    @Test
    void testRoseOfferCooldownOptOutBlockAndAcceptFlow() {
        PubAvatarProfile optOutTargetProfile = PubAvatarProfile.defaultForUser(12L);
        optOutTargetProfile.setAllowRoses(false);
        when(avatarRepository.findById(12L)).thenReturn(Optional.of(optOutTargetProfile));

        engine.tryJoin(student(11L, "Real Eleven", "RoseKnight"));
        engine.tryJoin(student(12L, "Real Twelve", "OptOutGhost"));
        engine.tryJoin(student(13L, "Real Thirteen", "AcceptGhost"));

        engine.updatePlayerMovement(101L, 11L, PubMoveDto.builder().x(0.0).z(0.0).animState("idle").build());
        engine.updatePlayerMovement(101L, 12L, PubMoveDto.builder().x(1.0).z(0.0).animState("idle").build());
        engine.updatePlayerMovement(101L, 13L, PubMoveDto.builder().x(1.2).z(0.5).animState("idle").build());

        // Target opted out -> blocked
        assertFalse(engine.offerRose(101L, 11L, new PubRoseOfferRequestDto("p_12")));

        // Valid target -> succeeds & delivers offerId
        reset(messagingTemplate);
        assertTrue(engine.offerRose(101L, 11L, new PubRoseOfferRequestDto("p_13")));

        ArgumentCaptor<PubRoseOfferDto> offerCap = ArgumentCaptor.forClass(PubRoseOfferDto.class);
        verify(messagingTemplate).convertAndSendToUser(eq("user13@campus.edu"), eq("/queue/pub/rose"), offerCap.capture());
        String offerId = offerCap.getValue().getOfferId();
        assertEquals("RoseKnight", offerCap.getValue().getFromGhostName());

        // Global cooldown 15s blocks immediate re-offer
        assertFalse(engine.offerRose(101L, 11L, new PubRoseOfferRequestDto("p_13")));

        // Advance 20s -> global cooldown passed, but per-target 60s cooldown still blocks p_13
        clock.advanceSeconds(20);
        assertFalse(engine.offerRose(101L, 11L, new PubRoseOfferRequestDto("p_13")));

        // Wrong user cannot respond to offer; real recipient accepts -> broadcasts ROSE_ACCEPTED
        assertFalse(engine.respondRose(101L, 12L, new PubRoseRespondDto(offerId, true)));
        reset(messagingTemplate);
        assertTrue(engine.respondRose(101L, 13L, new PubRoseRespondDto(offerId, true)));
        verify(messagingTemplate).convertAndSend(eq("/topic/pub/101/events"), (Object) any(Map.class));
    }

    @Test
    void testCelebrationCooldown() {
        engine.tryJoin(student(20L, "Real Twenty", "PartyGhost"));
        assertTrue(engine.triggerCelebration(101L, 20L));
        // Within 10s cooldown -> blocked
        assertFalse(engine.triggerCelebration(101L, 20L));
        // After 11s -> allowed
        clock.advanceSeconds(11);
        assertTrue(engine.triggerCelebration(101L, 20L));
    }

    private static final class MutableClock extends Clock {
        private Instant instant;
        private final ZoneId zone;

        private MutableClock(Instant instant, ZoneId zone) {
            this.instant = instant;
            this.zone = zone;
        }

        void advanceSeconds(long secs) {
            this.instant = this.instant.plusSeconds(secs);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(instant, zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}

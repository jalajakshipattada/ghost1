package com.ghostcommunity.backend;

import com.ghostcommunity.backend.model.College;
import com.ghostcommunity.backend.model.Section;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.payload.RallyPayload.*;
import com.ghostcommunity.backend.repository.SectionRepository;
import com.ghostcommunity.backend.repository.UserRepository;
import com.ghostcommunity.backend.service.NotificationService;
import com.ghostcommunity.backend.service.RallyMatchmakingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class RallyMatchmakingServiceTest {

    @Mock
    private SimpMessagingTemplate messagingTemplate;

    @Mock
    private SectionRepository sectionRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private NotificationService notificationService;

    @InjectMocks
    private RallyMatchmakingService rallyService;

    private College college;
    private Section cse1;
    private Section ece;
    private Section csdAdminAdded;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        ReflectionTestUtils.setField(rallyService, "notificationService", notificationService);
        college = College.builder().id(1L).name("Canara Engineering College").build();
        cse1 = Section.builder().id(10L).name("CSE-1").chip("CSE").college(college).rallyPoints(0).rallyWins(0).build();
        ece = Section.builder().id(11L).name("ECE").chip("ECE").college(college).rallyPoints(0).rallyWins(0).build();
        csdAdminAdded = Section.builder().id(12L).name("CSD").chip("CSD").college(college).rallyPoints(0).rallyWins(0).build();

        when(sectionRepository.findByCollegeId(1L)).thenReturn(List.of(cse1, ece, csdAdminAdded));
        when(sectionRepository.findByCollegeIdAndNameIgnoreCase(1L, "CSE-1")).thenReturn(Optional.of(cse1));
        when(sectionRepository.findByCollegeIdAndNameIgnoreCase(1L, "ECE")).thenReturn(Optional.of(ece));
        when(sectionRepository.findByCollegeIdAndNameIgnoreCase(1L, "CSD")).thenReturn(Optional.of(csdAdminAdded));
        when(sectionRepository.save(any(Section.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void testTopThreePointsRule_MultiPlayerSameAndDifferentSections() {
        RoomState room = rallyService.joinOrCreateRoom(JoinRequest.builder().playerId("p1").playerName("Varun").branch("CSE-1").collegeId(1L).build());
        String roomId = room.getRoomId();
        rallyService.joinOrCreateRoom(JoinRequest.builder().playerId("p2").playerName("Chirag").branch("CSE-1").collegeId(1L).build());
        rallyService.joinOrCreateRoom(JoinRequest.builder().playerId("p3").playerName("Asha").branch("ECE").collegeId(1L).build());
        rallyService.joinOrCreateRoom(JoinRequest.builder().playerId("p4").playerName("Rohan").branch("CSE-1").collegeId(1L).build());
        rallyService.joinOrCreateRoom(JoinRequest.builder().playerId("p5").playerName("Meera").branch("CSD").collegeId(1L).build());

        FinishEvent f1 = rallyService.recordFinish(FinishEvent.builder().playerId("p1").playerName("Varun").branch("CSE-1").collegeId(1L).roomId(roomId).build());
        FinishEvent f2 = rallyService.recordFinish(FinishEvent.builder().playerId("p2").playerName("Chirag").branch("CSE-1").collegeId(1L).roomId(roomId).build());
        FinishEvent f3 = rallyService.recordFinish(FinishEvent.builder().playerId("p3").playerName("Asha").branch("ECE").collegeId(1L).roomId(roomId).build());
        FinishEvent f4 = rallyService.recordFinish(FinishEvent.builder().playerId("p4").playerName("Rohan").branch("CSE-1").collegeId(1L).roomId(roomId).build());
        FinishEvent f5 = rallyService.recordFinish(FinishEvent.builder().playerId("p5").playerName("Meera").branch("CSD").collegeId(1L).roomId(roomId).build());

        assertEquals(1, f1.getRank());
        assertEquals(5, f1.getPointsAwarded());
        assertEquals(2, f2.getRank());
        assertEquals(3, f2.getPointsAwarded());
        assertEquals(3, f3.getRank());
        assertEquals(1, f3.getPointsAwarded());
        assertEquals(4, f4.getRank());
        assertEquals(0, f4.getPointsAwarded());
        assertEquals(5, f5.getRank());
        assertEquals(0, f5.getPointsAwarded());

        // CSE-1 had 1st (+5) and 2nd (+3), 4th (+0) -> total 8 pts
        assertEquals(8, cse1.getRallyPoints());
        assertEquals(1, cse1.getRallyWins());
        // ECE had 3rd (+1) -> total 1 pt
        assertEquals(1, ece.getRallyPoints());
        // CSD had 5th (+0) -> total 0 pts
        assertEquals(0, csdAdminAdded.getRallyPoints());
    }

    @Test
    void testTenPlayersSameSection_OnlyTopThreeAddPoints() {
        String roomId = null;
        for (int i = 1; i <= 10; i++) {
            RoomState r = rallyService.joinOrCreateRoom(
                    JoinRequest.builder().playerId("u" + i).playerName("Player" + i).branch("CSE-1").collegeId(1L).build());
            roomId = r.getRoomId();
        }
        assertNotNull(roomId);

        for (int i = 1; i <= 10; i++) {
            FinishEvent res = rallyService.recordFinish(
                    FinishEvent.builder().playerId("u" + i).playerName("Player" + i).branch("CSE-1").collegeId(1L).roomId(roomId).build());
            int expected = (i == 1) ? 5 : (i == 2) ? 3 : (i == 3) ? 1 : 0;
            assertEquals(expected, res.getPointsAwarded());
        }

        // Only top 3 contribute (5 + 3 + 1 = 9) even when all 10 belong to CSE-1
        assertEquals(9, cse1.getRallyPoints());
    }

    @Test
    void testUnlimitedPointsAccumulationBeyondHundred() {
        cse1.setRallyPoints(98);
        RoomState r = rallyService.joinOrCreateRoom(
                JoinRequest.builder().playerId("mp1").playerName("Varun").branch("CSE-1").collegeId(1L).build());
        rallyService.joinOrCreateRoom(
                JoinRequest.builder().playerId("mp2").playerName("Chirag").branch("ECE").collegeId(1L).build());

        FinishEvent win = rallyService.recordFinish(
                FinishEvent.builder().playerId("mp1").playerName("Varun").branch("CSE-1").collegeId(1L).roomId(r.getRoomId()).rank(1).build());

        assertEquals(5, win.getPointsAwarded());
        assertEquals(103, cse1.getRallyPoints());

        LeaderboardResponse lb = rallyService.getLeaderboard(1L);
        assertTrue(lb.isUnlimited());
        assertEquals(0, lb.getTargetPoints());
        assertEquals("CSE-1", lb.getLeadingBranch());
        assertEquals(103, lb.getStandings().get(0).getPoints());
        assertEquals(100, lb.getStandings().get(0).getPercentage());
    }

    @Test
    void testDynamicAdminAddedSectionsAppearInLeaderboard() {
        Section bioAdminAdded = Section.builder().id(99L).name("BIOTECH").chip("BIO").college(college).rallyPoints(12).rallyWins(2).build();
        when(sectionRepository.findByCollegeId(1L)).thenReturn(List.of(cse1, ece, csdAdminAdded, bioAdminAdded));

        LeaderboardResponse lb = rallyService.getLeaderboard(1L);
        List<String> branches = lb.getStandings().stream().map(BranchStanding::getBranch).toList();

        assertEquals(4, branches.size());
        assertTrue(branches.contains("BIOTECH"));
        assertTrue(branches.contains("CSD"));
        assertTrue(branches.contains("CSE-1"));
        assertTrue(branches.contains("ECE"));
        // Sorted by points descending: BIOTECH (12) is leader
        assertEquals("BIOTECH", lb.getLeadingBranch());
        assertFalse(branches.contains("MECH")); // No hardcoded sections outside DB
    }

    @Test
    void testSoloRaceAwardsZeroPointsAndDoesNotPersistWarPoints() {
        User varun = User.builder().id(5L).realName("Varun").ghostName("ShadowFox").college(college).primarySection(cse1).warPoints(100).build();
        when(userRepository.findByGhostNameAndCollegeId("Varun", 1L)).thenReturn(Optional.empty());
        when(userRepository.findByCollegeId(1L)).thenReturn(List.of(varun));

        // 1st in solo practice -> 0 pts, no branch or war points added
        FinishEvent soloWin = rallyService.recordFinish(
                FinishEvent.builder().playerId("Varun").playerName("Varun").branch("CSE-1").collegeId(1L).rank(1).solo(true).build());
        assertEquals(1, soloWin.getRank());
        assertEquals(0, soloWin.getPointsAwarded());
        assertEquals(0, cse1.getRallyPoints());
        assertEquals(0, cse1.getRallyWins());
        assertEquals(100, varun.getWarPoints());
        assertTrue(rallyService.getLeaderboard(1L).getRecentFinishes().isEmpty());
        verify(notificationService, never()).notifyRallySectionPoints(any(), any(), anyInt(), anyInt(), any(), anyInt(), any(), anyInt(), anyBoolean());
    }

    @Test
    void testSoloStartedNotifiesCollegeWithCooldown() {
        assertTrue(rallyService.notifySoloStarted(1L, 5L, "Chirag", "CSD"));
        verify(notificationService, times(1)).notifyRallySoloStarted(1L, 5L, "Chirag", "CSD");

        // Immediate repeat call by same user hits cooldown
        assertFalse(rallyService.notifySoloStarted(1L, 5L, "Chirag", "CSD"));
        verify(notificationService, times(1)).notifyRallySoloStarted(1L, 5L, "Chirag", "CSD");
    }

    @Test
    void testRoomStartsCountdownOnSecondPlayerAndLeaveRevertsOrRemoves() {
        RoomState r1 = rallyService.joinOrCreateRoom(
                JoinRequest.builder().playerId("101").playerName("Varun").branch("CSE-1").collegeId(1L).build());
        assertEquals("WAITING", r1.getStatus());
        assertEquals(1, r1.getPlayerCount());

        RoomState fetched = rallyService.getRoomState(1L, r1.getRoomId());
        assertNotNull(fetched);
        assertEquals("WAITING", fetched.getStatus());

        RoomState r2 = rallyService.joinOrCreateRoom(
                JoinRequest.builder().playerId("102").playerName("Chirag").branch("ECE").collegeId(1L).build());
        assertEquals(r1.getRoomId(), r2.getRoomId());
        assertEquals("COUNTDOWN", r2.getStatus());
        assertEquals(20, r2.getCountdown());
        assertEquals(2, r2.getPlayerCount());
        assertEquals("Varun", r2.getPlayers().get(0).getPlayerName());
        assertEquals("Chirag", r2.getPlayers().get(1).getPlayerName());

        // Player 2 leaves before launch -> room reverts to WAITING
        rallyService.leaveRoom(1L, r1.getRoomId(), "102");
        RoomState afterLeave = rallyService.getRoomState(1L, r1.getRoomId());
        assertNotNull(afterLeave);
        assertEquals("WAITING", afterLeave.getStatus());
        assertEquals(1, afterLeave.getPlayerCount());

        // Player 1 leaves -> empty waiting room cleaned up
        rallyService.leaveRoom(1L, r1.getRoomId(), "101");
        assertNull(rallyService.getRoomState(1L, r1.getRoomId()));
    }
}

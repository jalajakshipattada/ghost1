package com.ghostcommunity.backend;

import com.ghostcommunity.backend.controller.MessageController;
import com.ghostcommunity.backend.controller.WeirdStoryController;
import com.ghostcommunity.backend.model.College;
import com.ghostcommunity.backend.model.Message;
import com.ghostcommunity.backend.model.Section;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.model.UserStatus;
import com.ghostcommunity.backend.model.WeirdStory;
import com.ghostcommunity.backend.model.WeirdStoryPart;
import com.ghostcommunity.backend.payload.ChatResponsePayload;
import com.ghostcommunity.backend.repository.MessageReactionRepository;
import com.ghostcommunity.backend.repository.MessageRepository;
import com.ghostcommunity.backend.repository.ReportRepository;
import com.ghostcommunity.backend.repository.SectionReadRepository;
import com.ghostcommunity.backend.repository.SectionRepository;
import com.ghostcommunity.backend.repository.UserRepository;
import com.ghostcommunity.backend.repository.WeirdStoryPartRepository;
import com.ghostcommunity.backend.repository.WeirdStoryRepository;
import com.ghostcommunity.backend.security.UserDetailsImpl;
import com.ghostcommunity.backend.service.NotificationService;
import com.ghostcommunity.backend.service.WeirdStoryHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WeirdStoryTest {

    @Mock private WeirdStoryRepository weirdStoryRepository;
    @Mock private WeirdStoryPartRepository weirdStoryPartRepository;
    @Mock private MessageRepository messageRepository;
    @Mock private SectionRepository sectionRepository;
    @Mock private UserRepository userRepository;
    @Mock private SectionReadRepository sectionReadRepository;
    @Mock private MessageReactionRepository messageReactionRepository;
    @Mock private ReportRepository reportRepository;
    @Mock private SimpMessagingTemplate messagingTemplate;
    @Mock private NotificationService notificationService;

    @InjectMocks private WeirdStoryController weirdStoryController;
    @InjectMocks private MessageController messageController;

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private void authenticateAs(User user) {
        UserDetailsImpl principal = UserDetailsImpl.build(user);
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
        SecurityContextHolder.setContext(context);
    }

    private User makeUser(Long id, String realName, String ghostName, College college, Section section) {
        return User.builder()
                .id(id)
                .email("user" + id + "@college.edu")
                .realName(realName)
                .ghostName(ghostName)
                .gender("MALE")
                .passwordHash("hash")
                .status(UserStatus.ACTIVE)
                .college(college)
                .primarySection(section)
                .build();
    }

    @Test
    void startStoryNotifiesWithGhostNameOnlyAndBlocksStarterFromContinuing() {
        College college = College.builder().id(1L).name("Canara").build();
        Section section = Section.builder().id(10L).name("CSE-2").college(college).build();
        User starter = makeUser(11L, "Chirag SecretReal", "GhostRider", college, section);

        ReflectionTestUtils.setField(weirdStoryController, "notificationService", notificationService);
        authenticateAs(starter);

        when(userRepository.findByIdWithSectionAndCollege(11L)).thenReturn(Optional.of(starter));
        when(sectionRepository.findById(10L)).thenReturn(Optional.of(section));
        when(weirdStoryRepository.save(any(WeirdStory.class))).thenAnswer(inv -> {
            WeirdStory s = inv.getArgument(0);
            if (s.getId() == null) s.setId(50L);
            return s;
        });
        when(weirdStoryPartRepository.save(any(WeirdStoryPart.class))).thenAnswer(inv -> {
            WeirdStoryPart p = inv.getArgument(0);
            p.setId(100L);
            return p;
        });
        when(messageRepository.save(any(Message.class))).thenAnswer(inv -> {
            Message m = inv.getArgument(0);
            if (m.getId() == null) m.setId(900L);
            if (m.getCreatedAt() == null) m.setCreatedAt(LocalDateTime.now());
            return m;
        });

        ResponseEntity<?> res = weirdStoryController.startStory(10L, Map.of(
                "title", "Midnight Hostel Wi-Fi",
                "content", "Once upon a time in hostel block B everyone cheered"
        ));

        assertEquals(200, res.getStatusCode().value());
        ChatResponsePayload body = assertInstanceOf(ChatResponsePayload.class, res.getBody());
        assertEquals("STORY", body.getMessageType());
        assertEquals("GhostRider", body.getGhostName());
        assertTrue(body.getContent().startsWith("[STORY]"));
        assertFalse(body.getContent().contains("Chirag SecretReal"));
        assertFalse(body.getContent().contains("@college.edu"));

        ArgumentCaptor<ChatResponsePayload> wsCaptor = ArgumentCaptor.forClass(ChatResponsePayload.class);
        verify(messagingTemplate).convertAndSend(eq("/topic/section/10"), wsCaptor.capture());
        assertEquals("GhostRider", wsCaptor.getValue().getGhostName());
        assertFalse(wsCaptor.getValue().getContent().contains("Chirag SecretReal"));

        verify(notificationService).notifySectionWeirdStoryStarted(
                eq(1L), eq(10L), eq("CSE-2"), eq(11L), eq("GhostRider"),
                eq("Midnight Hostel Wi-Fi"), eq("Once upon a time in hostel block B everyone cheered"));

        // Starter cannot add another part
        WeirdStory savedStory = WeirdStory.builder()
                .id(50L).title("Midnight Hostel Wi-Fi").starter(starter).college(college).section(section)
                .targetWords(200).maxTurnWords(8).totalWords(10).completed(false).messageId(900L).build();
        WeirdStoryPart part1 = WeirdStoryPart.builder()
                .id(100L).story(savedStory).author(starter).partNumber(1).content("Once upon a time").wordCount(10).build();
        when(weirdStoryRepository.findByIdForUpdate(50L)).thenReturn(Optional.of(savedStory));
        when(weirdStoryPartRepository.findByStoryIdOrderByPartNumberAsc(50L)).thenReturn(List.of(part1));

        ResponseEntity<?> starterAgain = weirdStoryController.continueStory(50L, Map.of("content", "and then"));
        assertEquals(403, starterAgain.getStatusCode().value());
    }

    @Test
    void contributorTurnEnforces8WordsRaceCheckFinishesPast200AndSendsNoNotification() {
        College college = College.builder().id(1L).name("Canara").build();
        Section section = Section.builder().id(10L).name("CSE-2").college(college).build();
        User starter = makeUser(11L, "Starter Real", "GhostRider", college, section);
        User writerA = makeUser(12L, "Ananya Real", "NeonFox", college, section);
        User writerB = makeUser(13L, "Vikram Real", "CyberWolf", college, section);

        ReflectionTestUtils.setField(weirdStoryController, "notificationService", notificationService);

        WeirdStory story = WeirdStory.builder()
                .id(60L).title("Exam Twist").starter(starter).college(college).section(section)
                .targetWords(200).maxTurnWords(8).totalWords(195).completed(false).messageId(910L).build();
        WeirdStoryPart p1 = WeirdStoryPart.builder()
                .id(1L).story(story).author(starter).partNumber(1).content("Starter words...").wordCount(195).build();
        Message linkedMsg = Message.builder()
                .id(910L).author(starter).college(college).destinationSection(section)
                .messageType("STORY").content("[STORY]{}").build();

        // > 8 words rejected
        authenticateAs(writerA);
        when(userRepository.findByIdWithSectionAndCollege(12L)).thenReturn(Optional.of(writerA));
        when(weirdStoryRepository.findByIdForUpdate(60L)).thenReturn(Optional.of(story));
        when(weirdStoryPartRepository.findByStoryIdOrderByPartNumberAsc(60L)).thenReturn(List.of(p1));
        when(weirdStoryPartRepository.existsByStoryIdAndAuthorId(60L, 12L)).thenReturn(false);

        ResponseEntity<?> tooLong = weirdStoryController.continueStory(60L, Map.of(
                "content", "one two three four five six seven eight nine",
                "expectedLastPartNumber", 1
        ));
        assertEquals(400, tooLong.getStatusCode().value());

        // Race condition conflict when expectedLastPartNumber is stale
        ResponseEntity<?> conflict = weirdStoryController.continueStory(60L, Map.of(
                "content", "then everyone cheered",
                "expectedLastPartNumber", 0
        ));
        assertEquals(409, conflict.getStatusCode().value());

        // Valid 8-word turn pushes 195 -> 203 words and completes the story automatically!
        when(weirdStoryPartRepository.save(any(WeirdStoryPart.class))).thenAnswer(inv -> {
            WeirdStoryPart part = inv.getArgument(0);
            part.setId(2L);
            return part;
        });
        when(messageRepository.findById(910L)).thenReturn(Optional.of(linkedMsg));

        ResponseEntity<?> ok = weirdStoryController.continueStory(60L, Map.of(
                "content", "and the whole canteen started cheering loudly together",
                "expectedLastPartNumber", 1
        ));
        assertEquals(200, ok.getStatusCode().value());
        @SuppressWarnings("unchecked")
        Map<String, Object> okBody = assertInstanceOf(Map.class, ok.getBody());
        assertEquals(203, okBody.get("totalWords"));
        assertEquals(Boolean.TRUE, okBody.get("completed"));
        assertEquals("STORY_UPDATE", okBody.get("action"));
        assertFalse(okBody.get("content").toString().contains("Ananya Real"));
        assertFalse(okBody.get("content").toString().contains("Starter Real"));

        // Crucial requirement: NO push notification when others continue!
        verifyNoInteractions(notificationService);

        // Next user after completion gets 409 STORY_ENDED
        authenticateAs(writerB);
        when(userRepository.findByIdWithSectionAndCollege(13L)).thenReturn(Optional.of(writerB));
        ResponseEntity<?> afterEnd = weirdStoryController.continueStory(60L, Map.of(
                "content", "one more",
                "expectedLastPartNumber", 2
        ));
        assertEquals(409, afterEnd.getStatusCode().value());
    }

    @Test
    void deletingStoryMessageCascadesToStoryAndParts() {
        College college = College.builder().id(1L).name("Canara").build();
        Section section = Section.builder().id(10L).name("CSE-2").college(college).build();
        User starter = makeUser(11L, "Starter Real", "GhostRider", college, section);
        Message storyMsg = Message.builder()
                .id(920L).author(starter).college(college).destinationSection(section)
                .messageType("STORY").content("[STORY]{}").build();
        WeirdStory story = WeirdStory.builder().id(77L).starter(starter).college(college).section(section).messageId(920L).build();

        ReflectionTestUtils.setField(messageController, "weirdStoryRepository", weirdStoryRepository);
        ReflectionTestUtils.setField(messageController, "weirdStoryPartRepository", weirdStoryPartRepository);
        ReflectionTestUtils.setField(messageController, "reportRepository", reportRepository);

        authenticateAs(starter);
        when(userRepository.findById(11L)).thenReturn(Optional.of(starter));
        when(messageRepository.findById(920L)).thenReturn(Optional.of(storyMsg));
        when(weirdStoryRepository.findByMessageId(920L)).thenReturn(Optional.of(story));

        ResponseEntity<?> del = messageController.deleteMessage(920L);
        assertEquals(200, del.getStatusCode().value());

        verify(weirdStoryPartRepository).deleteByStoryId(77L);
        verify(weirdStoryRepository).delete(story);
        verify(messageRepository).delete(storyMsg);
        verify(messagingTemplate).convertAndSend(eq("/topic/section/10"), contains("\"DELETE\""));
        assertEquals(8, WeirdStoryHelper.MAX_TURN_WORDS);
    }
}

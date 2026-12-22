package com.ghostcommunity.backend;

import com.ghostcommunity.backend.controller.DirectMessageController;
import com.ghostcommunity.backend.controller.FeedController;
import com.ghostcommunity.backend.controller.MessageController;
import com.ghostcommunity.backend.controller.ModerationController;
import com.ghostcommunity.backend.model.*;
import com.ghostcommunity.backend.repository.*;
import com.ghostcommunity.backend.security.UserDetailsImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UserBlockModerationTest {

    @Mock private UserRepository userRepository;
    @Mock private MessageRepository messageRepository;
    @Mock private DirectMessageRepository directMessageRepository;
    @Mock private PostRepository postRepository;
    @Mock private ReportRepository reportRepository;
    @Mock private BlockRepository blockRepository;
    @Mock private PostLikeRepository postLikeRepository;
    @Mock private CommentRepository commentRepository;
    @Mock private CommentLikeRepository commentLikeRepository;
    @Mock private SavedPostRepository savedPostRepository;
    @Mock private SectionRepository sectionRepository;
    @Mock private SectionReadRepository sectionReadRepository;
    @Mock private MessageReactionRepository messageReactionRepository;
    @Mock private SimpMessagingTemplate messagingTemplate;
    @Mock private JdbcTemplate jdbcTemplate;

    private ModerationController moderationController;
    private FeedController feedController;
    private MessageController messageController;
    private DirectMessageController dmController;

    private User alice;
    private User bob;
    private College college;
    private Section section;

    @BeforeEach
    void setUp() {
        moderationController = new ModerationController(
                userRepository, messageRepository, directMessageRepository,
                postRepository, reportRepository, blockRepository
        );
        feedController = new FeedController(
                postRepository, postLikeRepository, commentRepository,
                commentLikeRepository, savedPostRepository, userRepository,
                sectionRepository, messagingTemplate, messageRepository,
                sectionReadRepository, jdbcTemplate
        );
        ReflectionTestUtils.setField(feedController, "blockRepository", blockRepository);

        messageController = new MessageController(
                messageRepository, userRepository, sectionRepository,
                messagingTemplate, sectionReadRepository, messageReactionRepository
        );
        ReflectionTestUtils.setField(messageController, "blockRepository", blockRepository);

        dmController = new DirectMessageController(
                directMessageRepository, userRepository, messagingTemplate
        );
        ReflectionTestUtils.setField(dmController, "blockRepository", blockRepository);

        college = College.builder().id(1L).name("Campus One").build();
        section = Section.builder().id(10L).name("CSE-A").college(college).build();

        alice = User.builder()
                .id(101L)
                .email("alice@campus.edu")
                .passwordHash("hash")
                .realName("Alice Real")
                .ghostName("ShadowAlice")
                .college(college)
                .primarySection(section)
                .build();

        bob = User.builder()
                .id(202L)
                .email("bob@campus.edu")
                .passwordHash("hash")
                .realName("Bob SecretReal")
                .ghostName("PhantomBob")
                .profileImageUrl("https://cdn.example.com/bob.jpg")
                .college(college)
                .primarySection(section)
                .build();

        UserDetailsImpl principal = UserDetailsImpl.build(alice);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities())
        );
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void blockFromGhostPostHidesRealIdentityInBlockedList() {
        Post ghostPost = Post.builder()
                .id(55L)
                .author(bob)
                .college(college)
                .content("Anonymous confession")
                .build();

        when(userRepository.findById(101L)).thenReturn(Optional.of(alice));
        when(postRepository.findById(55L)).thenReturn(Optional.of(ghostPost));
        when(blockRepository.findByBlockerIdAndBlockedId(101L, 202L)).thenReturn(Optional.empty());
        when(blockRepository.save(any(Block.class))).thenAnswer(inv -> {
            Block b = inv.getArgument(0);
            b.setId(900L);
            return b;
        });

        ResponseEntity<?> blockResp = moderationController.blockAuthorOfPost(55L);
        assertEquals(200, blockResp.getStatusCode().value());
        Map<?, ?> body = (Map<?, ?>) blockResp.getBody();
        assertEquals("PhantomBob", body.get("blockedLabel"));
        assertFalse(body.toString().contains("Bob SecretReal"));

        Block stored = Block.builder()
                .id(900L)
                .blocker(alice)
                .blocked(bob)
                .sourceMode("POST")
                .createdAt(LocalDateTime.now())
                .build();
        when(blockRepository.findByBlockerIdWithBlockedOrderByCreatedAtDesc(101L))
                .thenReturn(List.of(stored));

        ResponseEntity<?> listResp = moderationController.listBlockedUsers();
        assertEquals(200, listResp.getStatusCode().value());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) listResp.getBody();
        assertEquals(1, rows.size());
        assertEquals(true, rows.get(0).get("isAnonymous"));
        assertEquals("PhantomBob", rows.get(0).get("displayName"));
        assertEquals("", rows.get(0).get("profileImageUrl"));

        when(blockRepository.findBlockedIdsByBlockerId(101L)).thenReturn(List.of(202L));
        ResponseEntity<?> idsResp = moderationController.listBlockedUserIds();
        assertEquals(200, idsResp.getStatusCode().value());
        assertEquals(List.of(202L), idsResp.getBody());
    }

    @Test
    void feedSectionAndDmFilterBlockedUserContent() {
        Post bobPost = Post.builder()
                .id(11L).author(bob).college(college).content("Bob post").createdAt(LocalDateTime.now()).build();
        Post alicePost = Post.builder()
                .id(12L).author(alice).college(college).content("Alice post").createdAt(LocalDateTime.now()).build();

        when(userRepository.findByIdWithSectionAndCollege(101L)).thenReturn(Optional.of(alice));
        when(blockRepository.findBlockedIdsByBlockerId(101L)).thenReturn(List.of(202L));
        when(postRepository.findByIsPinnedTrueOrderByCreatedAtDesc()).thenReturn(List.of());
        when(postRepository.findTop200ByOrderByCreatedAtDesc()).thenReturn(List.of(bobPost, alicePost));
        when(postLikeRepository.getScoresByPostIds(any())).thenReturn(List.of());
        when(commentRepository.countCommentsByPostIds(any())).thenReturn(List.of());
        when(postLikeRepository.findUserVotesByPostIds(eq(101L), any())).thenReturn(List.of());
        when(savedPostRepository.findSavedPostIds(eq(101L), any())).thenReturn(List.of());

        ResponseEntity<?> feedResp = feedController.getFeed(0, 10, null, true);
        @SuppressWarnings("unchecked")
        Map<String, Object> feedBody = (Map<String, Object>) feedResp.getBody();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> feedPosts = (List<Map<String, Object>>) feedBody.get("content");
        assertEquals(1, feedPosts.size());
        assertEquals(12L, feedPosts.get(0).get("id"));

        // Section history hides Bob's message
        Message bobMsg = Message.builder()
                .id(31L).author(bob).destinationSection(section).college(college)
                .content("Spam").messageType("TEXT").createdAt(LocalDateTime.now()).build();
        Message aliceMsg = Message.builder()
                .id(32L).author(alice).destinationSection(section).college(college)
                .content("Hello").messageType("TEXT").createdAt(LocalDateTime.now()).build();
        when(userRepository.findById(101L)).thenReturn(Optional.of(alice));
        when(messageRepository.findByDestinationSectionIdOrderByCreatedAtAsc(10L))
                .thenReturn(List.of(bobMsg, aliceMsg));
        when(messageReactionRepository.countReactionsBySectionId(10L)).thenReturn(List.of());
        when(sectionReadRepository.findMaxLastReadMessageIdByOthers(10L, 101L)).thenReturn(null);
        when(messageRepository.findMaxIdByDestinationSectionId(10L)).thenReturn(32L);
        when(messageRepository.countByDestinationSectionId(10L)).thenReturn(2L);
        when(sectionRepository.findById(10L)).thenReturn(Optional.of(section));

        ResponseEntity<?> histResp = messageController.getSectionHistory(10L);
        List<?> histList = (List<?>) histResp.getBody();
        assertEquals(1, histList.size());

        // DM sending rejected when blocked
        when(userRepository.findById(202L)).thenReturn(Optional.of(bob));
        when(blockRepository.existsByBlockerIdAndBlockedId(202L, 101L)).thenReturn(true);
        ResponseEntity<?> dmResp = dmController.sendMessage(202L, "DIRECT", Map.of("content", "Hi", "messageType", "TEXT"));
        assertEquals(403, dmResp.getStatusCode().value());
    }
}

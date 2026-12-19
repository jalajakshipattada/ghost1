package com.ghostcommunity.backend;

import com.ghostcommunity.backend.controller.FeedController;
import com.ghostcommunity.backend.model.College;
import com.ghostcommunity.backend.model.Post;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.repository.*;
import com.ghostcommunity.backend.security.UserDetailsImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class FeedBatchFormattingTest {

    @Mock private PostRepository postRepository;
    @Mock private PostLikeRepository postLikeRepository;
    @Mock private CommentRepository commentRepository;
    @Mock private CommentLikeRepository commentLikeRepository;
    @Mock private SavedPostRepository savedPostRepository;
    @Mock private UserRepository userRepository;
    @Mock private SectionRepository sectionRepository;
    @Mock private SimpMessagingTemplate messagingTemplate;
    @Mock private MessageRepository messageRepository;
    @Mock private SectionReadRepository sectionReadRepository;
    @Mock private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @InjectMocks
    private FeedController feedController;

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @SuppressWarnings("unchecked")
    void getFeedSizeFiveUsesBatchedQueriesAndPreservesPostStats() {
        College college = College.builder().id(1L).name("Canara").build();
        User viewer = User.builder()
                .id(10L)
                .email("viewer@college.edu")
                .realName("Viewer")
                .ghostName("ViewerGhost")
                .passwordHash("hash")
                .college(college)
                .build();
        User author = User.builder()
                .id(20L)
                .email("author@college.edu")
                .realName("Real Author")
                .ghostName("Phantom")
                .passwordHash("hash")
                .profileImageUrl("https://pub-test.r2.dev/avatar.jpg")
                .college(college)
                .build();

        UserDetailsImpl principal = UserDetailsImpl.build(viewer);
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
        SecurityContextHolder.setContext(context);
        when(userRepository.findByIdWithSectionAndCollege(10L)).thenReturn(Optional.of(viewer));

        List<Post> posts = new ArrayList<>();
        for (long i = 1; i <= 7; i++) {
            posts.add(Post.builder()
                    .id(i)
                    .author(author)
                    .college(college)
                    .content(i % 2 == 0 ? "[DIRECT] Hello #" + i : "Anonymous note #" + i)
                    .mediaType("NONE")
                    .createdAt(LocalDateTime.now().minusMinutes(i))
                    .build());
        }

        when(postRepository.findByIsPinnedTrueOrderByCreatedAtDesc()).thenReturn(List.of());
        when(postRepository.findTop200ByOrderByCreatedAtDesc()).thenReturn(posts);
        when(commentRepository.countCommentsByPostIds(anyList()))
                .thenReturn(List.<Object[]>of(new Object[]{1L, 3L}, new Object[]{2L, 5L}));
        when(postLikeRepository.getScoresByPostIds(anyList()))
                .thenReturn(List.<Object[]>of(new Object[]{1L, 4}, new Object[]{2L, 9}));
        when(postLikeRepository.findUserVotesByPostIds(eq(10L), anyList()))
                .thenReturn(List.<Object[]>of(new Object[]{1L, 1}));
        when(savedPostRepository.findSavedPostIds(eq(10L), anyList()))
                .thenReturn(List.of(2L));

        ResponseEntity<?> res = feedController.getFeed(0, 5, null, true);
        assertEquals(200, res.getStatusCode().value());

        Map<String, Object> body = (Map<String, Object>) res.getBody();
        assertNotNull(body);
        assertEquals(2, body.get("totalPages"));
        assertEquals(7, body.get("totalElements"));

        List<Map<String, Object>> pageZero = (List<Map<String, Object>>) body.get("content");
        assertEquals(5, pageZero.size());

        // Never falls back to per-post N+1 queries during feed pagination
        verify(postLikeRepository, never()).getScoreByPostId(any());
        verify(postLikeRepository, never()).findByPostIdAndUserId(any(), any());
        verify(commentRepository, never()).countByPostId(any());
        verify(savedPostRepository, never()).existsByUserIdAndPostId(any(), any());

        verify(postLikeRepository).findUserVotesByPostIds(eq(10L), anyList());
        verify(savedPostRepository).findSavedPostIds(eq(10L), anyList());

        Map<String, Object> post1 = pageZero.stream()
                .filter(m -> Long.valueOf(1L).equals(((Number) m.get("id")).longValue()))
                .findFirst()
                .orElseThrow();
        assertEquals(4, post1.get("likesCount"));
        assertEquals(3L, ((Number) post1.get("commentsCount")).longValue());
        assertEquals(true, post1.get("isLikedByMe"));
        assertEquals(false, post1.get("isSavedByMe"));
        assertEquals("Phantom", post1.get("authorGhostName"));
        assertNull(post1.get("authorRealName"));
    }
}

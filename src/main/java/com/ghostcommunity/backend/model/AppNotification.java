package com.ghostcommunity.backend.model;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDateTime;

@Entity
@Table(name = "app_notifications", indexes = {
        @Index(name = "idx_app_notif_recipient_created", columnList = "recipient_id, created_at")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AppNotification {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "recipient_id", nullable = false)
    private User recipient;

    /**
     * Notification category: LIKE, RALLY_POINTS, DM, GHOST_CHAT, SECTION_CHAT, COLLEGE_CHAT
     */
    @Column(nullable = false, length = 32)
    private String type;

    @Column(nullable = false, length = 160)
    private String title;

    @Column(nullable = false, length = 500)
    private String body;

    /**
     * Navigation target id (postId, senderId, sectionId, or collegeId depending on type).
     */
    @Column(name = "target_id", length = 64)
    private String targetId;

    @Column(name = "chat_mode", length = 20)
    private String chatMode;

    @Column(name = "sender_name", length = 100)
    private String senderName;

    @Column(name = "is_read", nullable = false)
    @Builder.Default
    private boolean isRead = false;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}

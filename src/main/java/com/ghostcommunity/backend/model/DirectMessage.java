package com.ghostcommunity.backend.model;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;
import java.time.LocalDateTime;

@Entity
@Table(name = "direct_messages")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class DirectMessage {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "sender_id", nullable = false)
    private User sender;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "receiver_id", nullable = false)
    private User receiver;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String content;

    @Column(nullable = false)
    private String messageType; // "TEXT", "IMAGE"

    @Column(length = 10)
    private String chatMode; // "DIRECT" (real name shown) or "GHOST" (anonymous)

    @Column(name = "thread_key", length = 64)
    private String threadKey; // "DIRECT", "G2G", or "G2R_<initiatorId>_<targetId>"

    @Column(name = "deleted_by_sender")
    @Builder.Default
    private Boolean deletedBySender = false;

    @Column(name = "deleted_by_receiver")
    @Builder.Default
    private Boolean deletedByReceiver = false;

    @Column(name = "is_read")
    @Builder.Default
    private Boolean isRead = false;

    @Column(name = "reactions_json", length = 1000)
    private String reactionsJson;

    @Column(name = "reply_to_message_id")
    private Long replyToMessageId;

    @Column(name = "reply_to_sender", length = 120)
    private String replyToSender;

    @Column(name = "reply_to_preview", length = 300)
    private String replyToPreview;

    @Column(name = "reply_to_type", length = 32)
    private String replyToType;

    @Column(name = "unlock_at")
    private Instant unlockAt;

    @Column(name = "capsule_title", length = 160)
    private String capsuleTitle;

    @Column(name = "capsule_unlocked_notified")
    private Boolean capsuleUnlockedNotified;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        if (messageType == null) messageType = "TEXT";
        if (chatMode == null || chatMode.isBlank()) {
            chatMode = "DIRECT";
        } else {
            chatMode = chatMode.trim().toUpperCase();
        }
        if (threadKey == null || threadKey.isBlank()) {
            threadKey = "GHOST".equals(chatMode) ? "G2G" : "DIRECT";
        } else {
            threadKey = threadKey.trim().toUpperCase();
        }
        if (deletedBySender == null) deletedBySender = false;
        if (deletedByReceiver == null) deletedByReceiver = false;
        if (isRead == null) isRead = false;
    }

    @PreUpdate
    protected void onUpdate() {
        if (chatMode == null || chatMode.isBlank()) {
            chatMode = "DIRECT";
        } else {
            chatMode = chatMode.trim().toUpperCase();
        }
        if (threadKey == null || threadKey.isBlank()) {
            threadKey = "GHOST".equals(chatMode) ? "G2G" : "DIRECT";
        } else {
            threadKey = threadKey.trim().toUpperCase();
        }
    }
}

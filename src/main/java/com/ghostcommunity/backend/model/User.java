package com.ghostcommunity.backend.model;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "users", uniqueConstraints = {
    @UniqueConstraint(columnNames = {"ghost_name", "college_id"})
})
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class User {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private String email;

    @Column(nullable = false)
    private String passwordHash;

    // Private identity - never exposed in APIs unless Admin
    @Column(name = "real_name")
    private String realName;

    // Public identity for messages
    @Column(name = "ghost_name")
    private String ghostName;

    @Column(name = "profile_image_url")
    private String profileImageUrl;

    @Column(length = 10)
    private String gender; // "MALE" or "FEMALE"

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "college_id")
    private College college;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "primary_section_id")
    private Section primarySection;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private UserStatus status;

    @Column(name = "terms_accepted", nullable = false)
    private boolean termsAccepted;

    @Column(nullable = false)
    private boolean isAdmin = false;

    @Column(name = "war_points")
    @Builder.Default
    private Integer warPoints = 100;

    public int getWarPoints() {
        return warPoints != null ? warPoints : 100;
    }

    public void setWarPoints(int warPoints) {
        this.warPoints = warPoints;
    }

    @Column(name = "reset_token")
    private String resetToken;

    @Column(name = "token_expiry")
    private LocalDateTime tokenExpiry;

    @Column(name = "two_factor_enabled")
    @Builder.Default
    private Boolean twoFactorEnabled = false;

    public boolean isTwoFactorEnabled() {
        return Boolean.TRUE.equals(twoFactorEnabled);
    }

    public void setTwoFactorEnabled(boolean twoFactorEnabled) {
        this.twoFactorEnabled = twoFactorEnabled;
    }

    @Column(name = "two_factor_code")
    private String twoFactorCode;

    @Column(name = "two_factor_expiry")
    private LocalDateTime twoFactorExpiry;

    @Column(name = "warning_message", length = 500)
    private String warningMessage;

    @Column(name = "warning_count")
    @Builder.Default
    private Integer warningCount = 0;

    @Column(name = "suspension_reason", length = 500)
    private String suspensionReason;

    @Column(name = "fcm_token", length = 512)
    private String fcmToken;

    @Column(name = "notify_section_messages")
    @Builder.Default
    private Boolean notifySectionMessages = true;

    @Column(name = "notify_direct_messages")
    @Builder.Default
    private Boolean notifyDirectMessages = true;

    @Column(name = "notify_mentions_and_reveals")
    @Builder.Default
    private Boolean notifyMentionsAndReveals = true;

    @Column(name = "notify_sound_enabled")
    @Builder.Default
    private Boolean notifySoundEnabled = true;

    public boolean isNotifySectionMessages() {
        return !Boolean.FALSE.equals(notifySectionMessages);
    }

    public void setNotifySectionMessages(boolean enabled) {
        this.notifySectionMessages = enabled;
    }

    public boolean isNotifyDirectMessages() {
        return !Boolean.FALSE.equals(notifyDirectMessages);
    }

    public void setNotifyDirectMessages(boolean enabled) {
        this.notifyDirectMessages = enabled;
    }

    public boolean isNotifyMentionsAndReveals() {
        return !Boolean.FALSE.equals(notifyMentionsAndReveals);
    }

    public void setNotifyMentionsAndReveals(boolean enabled) {
        this.notifyMentionsAndReveals = enabled;
    }

    public boolean isNotifySoundEnabled() {
        return !Boolean.FALSE.equals(notifySoundEnabled);
    }

    public void setNotifySoundEnabled(boolean enabled) {
        this.notifySoundEnabled = enabled;
    }

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        if (status == null) {
            status = UserStatus.ONBOARDING_INCOMPLETE;
        }
    }
}

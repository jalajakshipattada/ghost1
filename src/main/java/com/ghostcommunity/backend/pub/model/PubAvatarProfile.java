package com.ghostcommunity.backend.pub.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/**
 * Stores each user's aesthetic Ghost Pub 3D avatar customization and privacy opt-outs.
 * Strictly isolated from realName/email so real identity never leaks in pub rooms.
 */
@Entity
@Table(name = "pub_avatar_profiles")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PubAvatarProfile {

    @Id
    @Column(name = "user_id")
    private Long userId;

    @Column(name = "hair_style", nullable = false, length = 40)
    @Builder.Default
    private String hairStyle = "beanie";

    @Column(name = "outfit_style", nullable = false, length = 40)
    @Builder.Default
    private String outfitStyle = "ghost_hoodie";

    @Column(name = "accessory", nullable = false, length = 40)
    @Builder.Default
    private String accessory = "none";

    @Column(name = "primary_color_hex", nullable = false, length = 12)
    @Builder.Default
    private String primaryColorHex = "#9333EA";

    @Column(name = "accent_color_hex", nullable = false, length = 12)
    @Builder.Default
    private String accentColorHex = "#22D3EE";

    @Column(name = "skin_tone_hex", nullable = false, length = 12)
    @Builder.Default
    private String skinToneHex = "#F1C27D";

    @Column(name = "allow_roses", nullable = false)
    @Builder.Default
    private boolean allowRoses = true;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    @PreUpdate
    void touch() {
        updatedAt = LocalDateTime.now();
    }

    public static PubAvatarProfile defaultForUser(Long userId) {
        return PubAvatarProfile.builder()
                .userId(userId)
                .hairStyle("beanie")
                .outfitStyle("ghost_hoodie")
                .accessory("none")
                .primaryColorHex("#9333EA")
                .accentColorHex("#22D3EE")
                .skinToneHex("#F1C27D")
                .allowRoses(true)
                .build();
    }
}

package com.ghostcommunity.backend.pub.payload;

import com.ghostcommunity.backend.pub.model.PubAvatarProfile;
import lombok.*;

import java.util.List;

/**
 * Ghost Pub Step 1 DTOs.
 * Privacy invariant: zero realName, zero email, zero phone/section leaks.
 */
public final class PubPayloads {

    private PubPayloads() {}

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PubAvatarDto {
        private String hairStyle;
        private String outfitStyle;
        private String accessory;
        private String primaryColorHex;
        private String accentColorHex;
        private String skinToneHex;
        private boolean allowRoses;

        public static PubAvatarDto fromEntity(PubAvatarProfile entity) {
            return PubAvatarDto.builder()
                    .hairStyle(entity.getHairStyle())
                    .outfitStyle(entity.getOutfitStyle())
                    .accessory(entity.getAccessory())
                    .primaryColorHex(entity.getPrimaryColorHex())
                    .accentColorHex(entity.getAccentColorHex())
                    .skinToneHex(entity.getSkinToneHex())
                    .allowRoses(entity.isAllowRoses())
                    .build();
        }
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PubStatusDto {
        private Long collegeId;
        private String state; // OPEN, FULL, CLOSED
        private boolean open;
        private boolean full;
        private boolean lastCall;
        private int activeCount;
        private int maxCapacity;
        private long secondsUntilClose;
        private long secondsUntilNextOpen;
        private String nextOpenAtIso;
        private boolean userWaitlisted;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PubPlayerSummaryDto {
        private String playerKey; // Opaque room key (never exposes raw DB email/realName)
        private String ghostName;
        private String gender; // MALE or FEMALE avatar selection hint (no realName/email)
        private PubAvatarDto avatar;
        private double x;
        private double z;
        private double yaw;
        private String animState;
        private Integer seatId;
        private String heldDrink;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PubJoinResultDto {
        private boolean allowed;
        private String reason; // JOINED, FULL, CLOSED
        private String message;
        private String myPlayerKey;
        private String myGhostName;
        private String myGender;
        private PubAvatarDto myAvatar;
        private PubStatusDto status;
        private List<PubPlayerSummaryDto> players;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PubMoveDto {
        private double x;
        private double z;
        private double yaw;
        private String animState;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PubRoomSnapshotDto {
        private Long collegeId;
        private int activeCount;
        private long serverTimestampMs;
        private List<PubPlayerSummaryDto> players;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PubProximityStateDto {
        private String clusterId;
        private String status; // ACTIVE, GRACE, NONE
        private int graceSecondsLeft;
        private int memberCount;
        private List<String> peerGhostNames;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PubChatSendDto {
        private String content;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PubChatMessageDto {
        private String messageId;
        private String clusterId;
        private String scope; // PROXIMITY or TABLE
        private Integer tableId;
        private String senderPlayerKey;
        private String senderGhostName;
        private String content;
        private long sentAtMs;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PubSitRequestDto {
        private int tableId; // 1 or 2
        private Integer seatIndex; // optional 0..4
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PubTableStateDto {
        private boolean seated;
        private Integer tableId;
        private Integer seatIndex;
        private int seatedCount;
        private List<String> peerGhostNames;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PubDrinkRequestDto {
        private String drinkId;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PubRoseOfferRequestDto {
        private String targetPlayerKey;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PubRoseOfferDto {
        private String offerId;
        private String fromPlayerKey;
        private String fromGhostName;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PubRoseRespondDto {
        private String offerId;
        private boolean accepted;
    }
}

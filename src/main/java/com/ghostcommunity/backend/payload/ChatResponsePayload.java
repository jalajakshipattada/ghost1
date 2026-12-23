package com.ghostcommunity.backend.payload;

import lombok.Builder;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;

@Getter @Setter @Builder
public class ChatResponsePayload {
    private String action;
    private Long messageId;
    private Long senderId;
    private String content;
    private String messageType;
    
    // The public anonymous identity
    private String ghostName;      // e.g. "GhostRider"
    private String primarySection; // e.g. "CSE-2"
    private String gender;         // e.g. "MALE" or "FEMALE"
    
    @com.fasterxml.jackson.annotation.JsonFormat(shape = com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", timezone = "UTC")
    private LocalDateTime createdAt;
    private Map<String, Long> reactions;
    private Boolean isSeen;
    private Boolean isMe;
    private Boolean isAdmin;
    private String chatMode;       // "DIRECT" or "GHOST" for 1-on-1 DMs
    private String threadKey;      // "DIRECT", "G2G", or "G2R_<initiatorId>_<targetId>"
    private String originThreadKey;
    private Boolean partnerRealKnown;
    private Long replyToMessageId;
    private String replyToSender;
    private String replyToPreview;
    private String replyToType;
    private Boolean isForwarded;

    // Time Capsule metadata (content is masked server-side until unlockAt for non-senders)
    private Boolean isCapsule;
    private Boolean isLocked;
    private Boolean capsuleLockedForOthers;
    private Instant unlockAt;
    private String capsuleTitle;
    private String capsuleMediaType;
    private Instant serverTime;
}


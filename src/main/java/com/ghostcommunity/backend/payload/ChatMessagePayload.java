package com.ghostcommunity.backend.payload;

import lombok.Getter;
import lombok.Setter;

@Getter @Setter
public class ChatMessagePayload {
    private String content;
    private String messageType; // TEXT, IMAGE, POLL, STICKER, etc.
    private Long replyToMessageId;
    private String replyToSender;
    private String replyToPreview;
    private String replyToType;
    private Boolean isForwarded;
    private String unlockAt;
    private String capsuleTitle;
}

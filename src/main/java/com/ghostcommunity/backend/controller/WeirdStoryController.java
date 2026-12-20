package com.ghostcommunity.backend.controller;

import com.ghostcommunity.backend.model.Message;
import com.ghostcommunity.backend.model.Section;
import com.ghostcommunity.backend.model.SectionRead;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.model.WeirdStory;
import com.ghostcommunity.backend.model.WeirdStoryPart;
import com.ghostcommunity.backend.payload.ChatResponsePayload;
import com.ghostcommunity.backend.payload.MessageResponse;
import com.ghostcommunity.backend.repository.MessageRepository;
import com.ghostcommunity.backend.repository.SectionReadRepository;
import com.ghostcommunity.backend.repository.SectionRepository;
import com.ghostcommunity.backend.repository.UserRepository;
import com.ghostcommunity.backend.repository.WeirdStoryPartRepository;
import com.ghostcommunity.backend.repository.WeirdStoryRepository;
import com.ghostcommunity.backend.security.UserDetailsImpl;
import com.ghostcommunity.backend.service.ChatReplyHelper;
import com.ghostcommunity.backend.service.NotificationService;
import com.ghostcommunity.backend.service.WeirdStoryHelper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@CrossOrigin(origins = "*", maxAge = 3600)
@RestController
@RequestMapping("/api/stories")
@RequiredArgsConstructor
public class WeirdStoryController {

    private final WeirdStoryRepository weirdStoryRepository;
    private final WeirdStoryPartRepository weirdStoryPartRepository;
    private final MessageRepository messageRepository;
    private final SectionRepository sectionRepository;
    private final UserRepository userRepository;
    private final SectionReadRepository sectionReadRepository;
    private final SimpMessagingTemplate messagingTemplate;

    @Autowired(required = false)
    private NotificationService notificationService;

    /**
     * POST /api/stories/section/{sectionId}
     * Creates a new Weird Story card in Community Chat (starter up to 192 words, max 200 total).
     * Sends 1 community notification using Ghost Name only (never exposes real names).
     */
    @PostMapping("/section/{sectionId}")
    @Transactional
    public ResponseEntity<?> startStory(
            @PathVariable Long sectionId,
            @RequestBody Map<String, Object> request) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        User starter = userRepository.findByIdWithSectionAndCollege(userDetails.getId()).orElseThrow();
        Section section = sectionRepository.findById(sectionId).orElseThrow();

        if (starter.getCollege() == null || section.getCollege() == null
                || !section.getCollege().getId().equals(starter.getCollege().getId())) {
            return ResponseEntity.status(403).body(new MessageResponse("Forbidden"));
        }

        String rawContent = extractString(request, "content");
        String cleanContent = WeirdStoryHelper.normalizeText(rawContent);
        int words = WeirdStoryHelper.countWords(cleanContent);
        if (words <= 0) {
            return ResponseEntity.badRequest().body(new MessageResponse("Please write an opening story."));
        }
        if (words > WeirdStoryHelper.MAX_STARTER_WORDS) {
            return ResponseEntity.badRequest().body(new MessageResponse(
                    "Opening story can have at most " + WeirdStoryHelper.MAX_STARTER_WORDS
                            + " words so others can continue within 200 words."));
        }

        String title = WeirdStoryHelper.normalizeTitle(extractString(request, "title"));

        WeirdStory story = WeirdStory.builder()
                .title(title)
                .starter(starter)
                .college(starter.getCollege())
                .section(section)
                .targetWords(WeirdStoryHelper.TARGET_WORDS)
                .maxTurnWords(WeirdStoryHelper.MAX_TURN_WORDS)
                .totalWords(words)
                .completed(false)
                .build();
        story = weirdStoryRepository.save(story);

        WeirdStoryPart firstPart = WeirdStoryPart.builder()
                .story(story)
                .author(starter)
                .partNumber(1)
                .content(cleanContent)
                .wordCount(words)
                .build();
        firstPart = weirdStoryPartRepository.save(firstPart);

        List<WeirdStoryPart> parts = List.of(firstPart);
        Map<String, Object> storyPayload = WeirdStoryHelper.buildStoryPayload(story, parts);
        String encodedContent = WeirdStoryHelper.encodeMessageContent(storyPayload);

        Message msg = Message.builder()
                .author(starter)
                .college(starter.getCollege())
                .destinationSection(section)
                .content(encodedContent)
                .messageType(WeirdStoryHelper.STORY_TYPE)
                .build();
        msg = messageRepository.save(msg);

        story.setMessageId(msg.getId());
        weirdStoryRepository.save(story);

        // Refresh story payload now that messageId is assigned
        storyPayload.put("messageId", msg.getId());
        encodedContent = WeirdStoryHelper.encodeMessageContent(storyPayload);
        msg.setContent(encodedContent);
        messageRepository.save(msg);

        // Advance starter's read pointer & section stats cleanly
        try {
            long totalMsgs = messageRepository.countByDestinationSectionId(sectionId);
            var readOpt = sectionReadRepository.findByUserIdAndSectionId(starter.getId(), sectionId);
            SectionRead sr = readOpt.orElseGet(() -> SectionRead.builder().user(starter).section(section).build());
            sr.setLastReadMessageId(msg.getId());
            sr.setLastReadCount(totalMsgs);
            sectionReadRepository.save(sr);
        } catch (Exception ignored) {}

        try {
            starter.setWarPoints(starter.getWarPoints() + 10);
            userRepository.save(starter);
        } catch (Exception ignored) {}

        try {
            section.setMessageCount(section.getMessageCount() + 1);
            sectionRepository.save(section);
        } catch (Exception ignored) {}

        boolean isStarterAdmin = starter.isAdmin();
        String ghostName = ChatReplyHelper.resolveSectionSenderName(starter);
        String secName = isStarterAdmin
                ? "System"
                : (starter.getPrimarySection() != null ? starter.getPrimarySection().getName() : "");

        ChatResponsePayload chatPayload = ChatResponsePayload.builder()
                .messageId(msg.getId())
                .senderId(starter.getId())
                .content(encodedContent)
                .messageType(WeirdStoryHelper.STORY_TYPE)
                .ghostName(ghostName)
                .primarySection(secName)
                .gender(isStarterAdmin ? null : starter.getGender())
                .isAdmin(isStarterAdmin)
                .createdAt(msg.getCreatedAt())
                .isSeen(false)
                .build();

        messagingTemplate.convertAndSend("/topic/section/" + sectionId, chatPayload);

        if (notificationService != null) {
            notificationService.notifySectionWeirdStoryStarted(
                    section.getCollege().getId(),
                    section.getId(),
                    section.getName(),
                    starter.getId(),
                    ghostName,
                    title,
                    cleanContent);
        }

        ChatResponsePayload senderResponse = ChatResponsePayload.builder()
                .messageId(msg.getId())
                .senderId(starter.getId())
                .content(encodedContent)
                .messageType(WeirdStoryHelper.STORY_TYPE)
                .ghostName(ghostName)
                .primarySection(secName)
                .gender(isStarterAdmin ? null : starter.getGender())
                .isAdmin(isStarterAdmin)
                .createdAt(msg.getCreatedAt())
                .isSeen(false)
                .isMe(true)
                .build();

        return ResponseEntity.ok(senderResponse);
    }

    /**
     * POST /api/stories/{storyId}/parts
     * Appends up to 8 words from another Ghost in the same college.
     * Serialized via PESSIMISTIC_WRITE lock; checks expectedPartCount to prevent race conditions.
     * Does NOT send push notifications (updates the single card live via WebSocket only).
     */
    @PostMapping("/{storyId}/parts")
    @Transactional
    public ResponseEntity<?> continueStory(
            @PathVariable Long storyId,
            @RequestBody Map<String, Object> request) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        User contributor = userRepository.findByIdWithSectionAndCollege(userDetails.getId()).orElseThrow();

        WeirdStory story = weirdStoryRepository.findByIdForUpdate(storyId).orElse(null);
        if (story == null) {
            return ResponseEntity.notFound().build();
        }
        if (contributor.getCollege() == null || story.getCollege() == null
                || !story.getCollege().getId().equals(contributor.getCollege().getId())) {
            return ResponseEntity.status(403).body(new MessageResponse("Forbidden"));
        }

        List<WeirdStoryPart> existingParts = weirdStoryPartRepository.findByStoryIdOrderByPartNumberAsc(storyId);

        if (Boolean.TRUE.equals(story.getCompleted()) || story.getTotalWords() >= story.getTargetWords()) {
            return ResponseEntity.status(409).body(buildConflictBody(
                    story, existingParts, "STORY_ENDED",
                    "This Weird Story has already ended at " + story.getTotalWords() + " words."));
        }

        if (story.getStarter() != null && story.getStarter().getId().equals(contributor.getId())) {
            return ResponseEntity.status(403).body(new MessageResponse(
                    "As the starter, you cannot add more parts to this story."));
        }

        if (weirdStoryPartRepository.existsByStoryIdAndAuthorId(storyId, contributor.getId())) {
            return ResponseEntity.status(403).body(new MessageResponse(
                    "You have already contributed your 8-word turn to this story."));
        }

        String rawContent = extractString(request, "content");
        String cleanContent = WeirdStoryHelper.normalizeText(rawContent);
        int words = WeirdStoryHelper.countWords(cleanContent);
        if (words <= 0) {
            return ResponseEntity.badRequest().body(new MessageResponse("Write 1 to 8 words to continue the story."));
        }
        int maxTurn = story.getMaxTurnWords() != null ? story.getMaxTurnWords() : WeirdStoryHelper.MAX_TURN_WORDS;
        if (words > maxTurn) {
            return ResponseEntity.badRequest().body(new MessageResponse(
                    "Each continuation can have at most " + maxTurn + " words."));
        }

        Integer expectedLastPart = parseInteger(request != null ? request.get("expectedLastPartNumber") : null);
        int currentPartCount = existingParts.size();
        if (expectedLastPart != null && expectedLastPart != currentPartCount) {
            return ResponseEntity.status(409).body(buildConflictBody(
                    story, existingParts, "PART_CONFLICT",
                    "Another Ghost just added the next line! Review the update and tap Send again."));
        }

        int nextPartNum = currentPartCount + 1;
        WeirdStoryPart newPart = WeirdStoryPart.builder()
                .story(story)
                .author(contributor)
                .partNumber(nextPartNum)
                .content(cleanContent)
                .wordCount(words)
                .build();
        newPart = weirdStoryPartRepository.save(newPart);

        int newTotalWords = story.getTotalWords() + words;
        boolean nowCompleted = newTotalWords >= story.getTargetWords();
        story.setTotalWords(newTotalWords);
        story.setCompleted(nowCompleted);
        weirdStoryRepository.save(story);

        List<WeirdStoryPart> allParts = new java.util.ArrayList<>(existingParts);
        allParts.add(newPart);
        Map<String, Object> storyPayload = WeirdStoryHelper.buildStoryPayload(story, allParts);
        String encodedContent = WeirdStoryHelper.encodeMessageContent(storyPayload);

        if (story.getMessageId() != null) {
            messageRepository.findById(story.getMessageId()).ifPresent(msg -> {
                msg.setContent(encodedContent);
                messageRepository.save(msg);
            });
        }

        Map<String, Object> wsEvent = new LinkedHashMap<>(storyPayload);
        wsEvent.put("action", "STORY_UPDATE");
        wsEvent.put("content", encodedContent);

        if (story.getSection() != null && story.getSection().getId() != null) {
            messagingTemplate.convertAndSend("/topic/section/" + story.getSection().getId(), (Object) wsEvent);
        }

        // Intentional rule: NO push notifications when others continue the story.
        return ResponseEntity.ok(wsEvent);
    }

    /**
     * GET /api/stories/{storyId}
     * Returns full Weird Story parts using Ghost identities only.
     */
    @GetMapping("/{storyId}")
    @Transactional(readOnly = true)
    public ResponseEntity<?> getStory(@PathVariable Long storyId) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        User viewer = userRepository.findById(userDetails.getId()).orElseThrow();

        WeirdStory story = weirdStoryRepository.findById(storyId).orElse(null);
        if (story == null) {
            return ResponseEntity.notFound().build();
        }
        if (viewer.getCollege() == null || story.getCollege() == null
                || !story.getCollege().getId().equals(viewer.getCollege().getId())) {
            return ResponseEntity.status(403).body(new MessageResponse("Forbidden"));
        }

        List<WeirdStoryPart> parts = weirdStoryPartRepository.findByStoryIdOrderByPartNumberAsc(storyId);
        return ResponseEntity.ok(WeirdStoryHelper.buildStoryPayload(story, parts));
    }

    private Map<String, Object> buildConflictBody(
            WeirdStory story,
            List<WeirdStoryPart> parts,
            String code,
            String message) {
        Map<String, Object> storyPayload = WeirdStoryHelper.buildStoryPayload(story, parts);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("conflictCode", code);
        body.put("message", message);
        body.put("story", storyPayload);
        return body;
    }

    private static String extractString(Map<String, Object> map, String key) {
        if (map == null) return null;
        Object v = map.get(key);
        return v != null ? v.toString() : null;
    }

    private static Integer parseInteger(Object val) {
        if (val instanceof Number n) return n.intValue();
        if (val == null) return null;
        try {
            return Integer.parseInt(val.toString().trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}

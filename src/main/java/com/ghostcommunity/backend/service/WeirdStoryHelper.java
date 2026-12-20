package com.ghostcommunity.backend.service;

import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.model.WeirdStory;
import com.ghostcommunity.backend.model.WeirdStoryPart;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure helper for Weird Story word counting, Ghost-only serialization, and message formatting.
 * Guarantees real names, emails, or avatars are never included in story payloads.
 */
public final class WeirdStoryHelper {

    public static final String STORY_PREFIX = "[STORY]";
    public static final String STORY_TYPE = "STORY";
    public static final int TARGET_WORDS = 200;
    public static final int MAX_TURN_WORDS = 8;
    public static final int MAX_STARTER_WORDS = TARGET_WORDS - MAX_TURN_WORDS; // 192 words max so others can always continue

    private WeirdStoryHelper() {}

    public static int countWords(String text) {
        if (text == null) return 0;
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return 0;
        return trimmed.split("\\s+").length;
    }

    public static String normalizeText(String raw) {
        if (raw == null) return "";
        return raw.replaceAll("\\s+", " ").trim();
    }

    public static String normalizeTitle(String rawTitle) {
        if (rawTitle == null) return "Weird Story";
        String clean = rawTitle.replaceAll("\\s+", " ").trim();
        if (clean.isEmpty()) return "Weird Story";
        return clean.length() > 80 ? clean.substring(0, 77) + "..." : clean;
    }

    public static Map<String, Object> buildStoryPayload(WeirdStory story, List<WeirdStoryPart> parts) {
        Map<String, Object> payload = new LinkedHashMap<>();
        Long storyId = story.getId();
        payload.put("storyId", storyId);
        payload.put("id", storyId);
        payload.put("messageId", story.getMessageId());
        payload.put("title", normalizeTitle(story.getTitle()));
        payload.put("targetWords", story.getTargetWords() != null ? story.getTargetWords() : TARGET_WORDS);
        payload.put("maxTurnWords", story.getMaxTurnWords() != null ? story.getMaxTurnWords() : MAX_TURN_WORDS);

        User starter = story.getStarter();
        payload.put("starterGhostName", ChatReplyHelper.resolveSectionSenderName(starter));
        if (starter != null && starter.getId() != null) {
            payload.put("starterId", starter.getId());
        }

        List<Map<String, Object>> partDtos = new ArrayList<>();
        List<Long> contributorIds = new ArrayList<>();
        int runningWords = 0;

        if (parts != null) {
            for (WeirdStoryPart p : parts) {
                User author = p.getAuthor();
                String ghostName = ChatReplyHelper.resolveSectionSenderName(author);
                boolean isAdmin = author != null && author.isAdmin();
                String sectionName = isAdmin
                        ? "System"
                        : ((author != null && author.getPrimarySection() != null && author.getPrimarySection().getName() != null)
                                ? author.getPrimarySection().getName()
                                : "");
                int wc = p.getWordCount() != null ? p.getWordCount() : countWords(p.getContent());
                runningWords += wc;

                if (author != null && author.getId() != null && !contributorIds.contains(author.getId())) {
                    contributorIds.add(author.getId());
                }

                Map<String, Object> pm = new LinkedHashMap<>();
                pm.put("partNumber", p.getPartNumber());
                pm.put("ghostName", ghostName);
                pm.put("primarySection", sectionName);
                pm.put("gender", isAdmin ? null : (author != null ? author.getGender() : null));
                pm.put("content", p.getContent());
                pm.put("wordCount", wc);
                pm.put("isStarter", Integer.valueOf(1).equals(p.getPartNumber()));
                partDtos.add(pm);
            }
        }

        int finalTotal = Math.max(runningWords, story.getTotalWords() != null ? story.getTotalWords() : 0);
        int target = story.getTargetWords() != null ? story.getTargetWords() : TARGET_WORDS;
        boolean completed = Boolean.TRUE.equals(story.getCompleted()) || finalTotal >= target;

        payload.put("totalWords", finalTotal);
        payload.put("completed", completed);
        payload.put("partCount", partDtos.size());
        payload.put("contributorIds", contributorIds);
        payload.put("parts", partDtos);
        return payload;
    }

    public static String encodeMessageContent(Map<String, Object> storyPayload) {
        StringBuilder sb = new StringBuilder(STORY_PREFIX);
        appendJsonValue(sb, storyPayload);
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static void appendJsonValue(StringBuilder sb, Object val) {
        if (val == null) {
            sb.append("null");
        } else if (val instanceof Boolean || val instanceof Number) {
            sb.append(val);
        } else if (val instanceof Map<?, ?> map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                appendJsonString(sb, String.valueOf(entry.getKey()));
                sb.append(':');
                appendJsonValue(sb, entry.getValue());
            }
            sb.append('}');
        } else if (val instanceof Iterable<?> list) {
            sb.append('[');
            boolean first = true;
            for (Object item : list) {
                if (!first) sb.append(',');
                first = false;
                appendJsonValue(sb, item);
            }
            sb.append(']');
        } else {
            appendJsonString(sb, String.valueOf(val));
        }
    }

    private static void appendJsonString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (ch < 0x20) {
                        sb.append(String.format("\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
                }
            }
        }
        sb.append('"');
    }
}

package com.ghostcommunity.backend.controller;

import com.ghostcommunity.backend.model.*;
import com.ghostcommunity.backend.payload.MessageResponse;
import com.ghostcommunity.backend.repository.*;
import com.ghostcommunity.backend.security.UserDetailsImpl;
import com.ghostcommunity.backend.service.NotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@CrossOrigin(origins = "*", maxAge = 3600)
@RestController
@RequestMapping("/api/polls")
@RequiredArgsConstructor
public class PollController {

    private final PollRepository pollRepository;
    private final PollOptionRepository pollOptionRepository;
    private final PollVoteRepository pollVoteRepository;
    private final UserRepository userRepository;

    @Autowired(required = false)
    private MessageRepository messageRepository;

    @Autowired(required = false)
    private DirectMessageRepository directMessageRepository;

    @Autowired(required = false)
    private SimpMessagingTemplate messagingTemplate;

    @Autowired(required = false)
    private NotificationService notificationService;

    // Lightweight DTO for creating a poll
    public record CreatePollRequest(String question, List<String> options) {}

    // 1. Fetch live poll data with current user vote status
    @GetMapping("/{pollId}")
    public ResponseEntity<?> getPoll(@PathVariable Long pollId) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        Long myId = null;
        if (authentication != null && authentication.getPrincipal() instanceof UserDetailsImpl u) {
            myId = u.getId();
        }

        Poll poll = pollRepository.findById(pollId).orElse(null);
        if (poll == null) {
            return ResponseEntity.notFound().build();
        }

        return ResponseEntity.ok(buildPollPayload(poll, myId, null));
    }

    // 1b. WhatsApp-style "View Votes" endpoint — strictly exposes Ghost Identities only (never Real Name or photo)
    @GetMapping("/{pollId}/votes")
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public ResponseEntity<?> getPollVotes(@PathVariable Long pollId) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        Long myId = null;
        if (authentication != null && authentication.getPrincipal() instanceof UserDetailsImpl u) {
            myId = u.getId();
        }

        Poll poll = pollRepository.findById(pollId).orElse(null);
        if (poll == null) {
            return ResponseEntity.notFound().build();
        }

        List<PollOption> options = pollOptionRepository.findByPollIdOrderByIdAsc(poll.getId());
        List<PollVote> allVotes = pollVoteRepository.findByPollIdOrderByIdAsc(poll.getId());

        Map<Long, List<Map<String, Object>>> votersByOption = new java.util.HashMap<>();
        if (allVotes != null) {
            for (PollVote v : allVotes) {
                if (v.getOption() == null || v.getOption().getId() == null || v.getUser() == null) {
                    continue;
                }
                User voter = v.getUser();
                String gName = (voter.getGhostName() != null && !voter.getGhostName().isBlank())
                        ? voter.getGhostName().trim()
                        : "Ghost";
                String sectionName = (voter.getPrimarySection() != null && voter.getPrimarySection().getName() != null)
                        ? voter.getPrimarySection().getName().trim()
                        : "";
                String gender = voter.getGender() != null ? voter.getGender() : "";
                boolean isMe = myId != null && myId.equals(voter.getId());

                Map<String, Object> voterMap = new java.util.HashMap<>();
                voterMap.put("isMe", isMe);
                voterMap.put("ghostName", gName);
                voterMap.put("primarySection", sectionName);
                voterMap.put("gender", gender);

                votersByOption.computeIfAbsent(v.getOption().getId(), k -> new java.util.ArrayList<>())
                        .add(voterMap);
            }
        }

        List<Map<String, Object>> optionDetails = new java.util.ArrayList<>();
        int totalVotes = 0;
        for (PollOption o : options) {
            List<Map<String, Object>> voters = votersByOption.getOrDefault(o.getId(), java.util.Collections.emptyList());
            int count = voters.size();
            totalVotes += count;
            Map<String, Object> om = new java.util.HashMap<>();
            om.put("id", o.getId());
            om.put("text", o.getText());
            om.put("voteCount", count);
            om.put("voters", voters);
            optionDetails.add(om);
        }

        Map<String, Object> res = new java.util.HashMap<>();
        res.put("id", poll.getId());
        res.put("pollId", poll.getId());
        res.put("question", poll.getQuestion());
        res.put("totalVotes", totalVotes);
        res.put("options", optionDetails);
        return ResponseEntity.ok(res);
    }

    private Map<String, Object> buildPollPayload(Poll poll, Long viewerId, String statusMessage) {
        return buildPollPayload(poll, viewerId, statusMessage, false);
    }

    private Map<String, Object> buildPollPayload(Poll poll, Long viewerId, String statusMessage, boolean forceUnvoted) {
        List<PollOption> options = pollOptionRepository.findByPollIdOrderByIdAsc(poll.getId());
        List<PollVote> allVotes = pollVoteRepository.findByPollIdOrderByIdAsc(poll.getId());
        boolean hasVoteRows = allVotes != null && !allVotes.isEmpty();

        Map<Long, Integer> countsByOption = new java.util.HashMap<>();
        Long votedOptionId = null;
        boolean hasVoted = false;

        if (hasVoteRows) {
            for (PollVote v : allVotes) {
                if (v.getOption() == null || v.getOption().getId() == null) {
                    continue;
                }
                Long optId = v.getOption().getId();
                countsByOption.merge(optId, 1, Integer::sum);
                if (!forceUnvoted && viewerId != null && v.getUser() != null && viewerId.equals(v.getUser().getId())) {
                    hasVoted = true;
                    votedOptionId = optId;
                }
            }
        } else if (!forceUnvoted && viewerId != null) {
            var voteOpt = pollVoteRepository.findByPollIdAndUserId(poll.getId(), viewerId);
            if (voteOpt.isPresent()) {
                hasVoted = true;
                votedOptionId = voteOpt.get().getOption() != null ? voteOpt.get().getOption().getId() : null;
            }
        }

        int totalVotes = 0;
        List<Map<String, Object>> optionMaps = new java.util.ArrayList<>();
        for (PollOption o : options) {
            int optCount = hasVoteRows ? countsByOption.getOrDefault(o.getId(), 0) : o.getVoteCount();
            totalVotes += optCount;
            Map<String, Object> om = new java.util.HashMap<>();
            om.put("id", o.getId());
            om.put("text", o.getText());
            om.put("voteCount", optCount);
            optionMaps.add(om);
        }

        Map<String, Object> res = new java.util.HashMap<>();
        res.put("id", poll.getId());
        res.put("pollId", poll.getId());
        res.put("question", poll.getQuestion());
        res.put("options", optionMaps);
        res.put("totalVotes", totalVotes);
        res.put("hasVoted", hasVoted);
        res.put("votedOptionId", votedOptionId);
        if (statusMessage != null) {
            res.put("message", statusMessage);
        }
        return res;
    }

    private void broadcastAndNotifyPollVote(Poll poll, User voter, PollOption votedOption, boolean isNewVote) {
        Long sectionId = null;
        String sectionName = null;
        Long collegeId = null;
        if (messageRepository != null) {
            List<Message> pollMsgs = messageRepository.findPollMessages(poll.getId());
            if (pollMsgs != null && !pollMsgs.isEmpty()) {
                Message msg = pollMsgs.get(0);
                if (msg.getDestinationSection() != null) {
                    sectionId = msg.getDestinationSection().getId();
                    sectionName = msg.getDestinationSection().getName();
                }
                if (msg.getCollege() != null) {
                    collegeId = msg.getCollege().getId();
                }
            }
        }

        if (sectionId != null && messagingTemplate != null) {
            Map<String, Object> payload = buildPollPayload(poll, null, null);
            payload.put("action", "POLL_UPDATE");
            payload.remove("hasVoted");
            payload.remove("votedOptionId");
            messagingTemplate.convertAndSend("/topic/section/" + sectionId, (Object) payload);
        }

        if (directMessageRepository != null && messagingTemplate != null) {
            List<DirectMessage> dmPolls = directMessageRepository.findPollDirectMessages(poll.getId());
            if (dmPolls != null && !dmPolls.isEmpty()) {
                Map<String, Object> dmPayload = buildPollPayload(poll, null, null);
                dmPayload.put("action", "POLL_UPDATE");
                dmPayload.remove("hasVoted");
                dmPayload.remove("votedOptionId");
                java.util.Set<Long> targets = new java.util.HashSet<>();
                for (DirectMessage dm : dmPolls) {
                    if (dm.getSender() != null && dm.getSender().getId() != null) {
                        targets.add(dm.getSender().getId());
                    }
                    if (dm.getReceiver() != null && dm.getReceiver().getId() != null) {
                        targets.add(dm.getReceiver().getId());
                    }
                }
                for (Long uid : targets) {
                    messagingTemplate.convertAndSend("/topic/user/" + uid, (Object) dmPayload);
                }
            }
        }

        if (isNewVote
                && notificationService != null
                && poll.getAuthor() != null
                && poll.getAuthor().getId() != null
                && !poll.getAuthor().getId().equals(voter.getId())) {
            notificationService.notifyPollVote(
                    poll.getAuthor().getId(),
                    voter.getId(),
                    voter.getGhostName(),
                    poll.getQuestion(),
                    votedOption.getText(),
                    sectionId,
                    sectionName,
                    collegeId
            );
        }
    }

    @PostMapping("/create")
    public ResponseEntity<?> createPoll(@RequestBody CreatePollRequest request) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        User author = userRepository.findById(userDetails.getId()).orElseThrow();

        if (request.options().size() < 2) {
            return ResponseEntity.badRequest().body(new MessageResponse("A poll must have at least 2 options."));
        }

        // 1. Save the Poll Question
        Poll poll = Poll.builder()
                .question(request.question())
                .author(author)
                .build();
        poll = pollRepository.save(poll);

        // 2. Save the Options dynamically
        List<Map<String, Object>> savedOptions = new java.util.ArrayList<>();
        for (String optionText : request.options()) {
            PollOption option = PollOption.builder()
                    .text(optionText)
                    .poll(poll)
                    .voteCount(0)
                    .build();
            option = pollOptionRepository.save(option);
            savedOptions.add(Map.of("id", option.getId(), "text", option.getText(), "voteCount", 0));
        }

        // Return the Poll ID and options to the mobile app
        return ResponseEntity.ok(Map.of(
                "pollId", poll.getId(),
                "question", poll.getQuestion(),
                "options", savedOptions,
                "message", "Poll created successfully"
        ));
    }

    @PostMapping("/{pollId}/vote/{optionId}")
    @org.springframework.transaction.annotation.Transactional
    public ResponseEntity<?> voteOnPoll(@PathVariable Long pollId, @PathVariable Long optionId) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        User user = userRepository.findById(userDetails.getId()).orElseThrow();

        Poll poll = pollRepository.findById(pollId)
                .orElseThrow(() -> new RuntimeException("Poll not found"));

        PollOption option = pollOptionRepository.findById(optionId)
                .orElseThrow(() -> new RuntimeException("Option not found"));

        if (!option.getPoll().getId().equals(poll.getId())) {
            return ResponseEntity.badRequest().body(new MessageResponse("Invalid option for this poll."));
        }

        // WhatsApp Style: Allow toggling (removing) OR switching vote
        var existingVoteOpt = pollVoteRepository.findByPollIdAndUserId(poll.getId(), user.getId());
        if (existingVoteOpt.isPresent()) {
            PollVote existing = existingVoteOpt.get();
            if (existing.getOption().getId().equals(option.getId())) {
                option.setVoteCount(Math.max(0, option.getVoteCount() - 1));
                pollOptionRepository.save(option);
                pollVoteRepository.delete(existing);
                pollVoteRepository.flush();

                broadcastAndNotifyPollVote(poll, user, option, false);
                return ResponseEntity.ok(buildPollPayload(poll, user.getId(), "Vote removed", true));
            }
            PollOption prevOpt = existing.getOption();
            prevOpt.setVoteCount(Math.max(0, prevOpt.getVoteCount() - 1));
            pollOptionRepository.save(prevOpt);

            existing.setOption(option);
            pollVoteRepository.save(existing);

            option.setVoteCount(option.getVoteCount() + 1);
            pollOptionRepository.save(option);

            broadcastAndNotifyPollVote(poll, user, option, false);
            return ResponseEntity.ok(buildPollPayload(poll, user.getId(), "Vote switched successfully!"));
        }

        // Record the new vote
        PollVote vote = PollVote.builder()
                .poll(poll)
                .option(option)
                .user(user)
                .build();
        pollVoteRepository.save(vote);

        // Increment the public vote count
        option.setVoteCount(option.getVoteCount() + 1);
        pollOptionRepository.save(option);

        broadcastAndNotifyPollVote(poll, user, option, true);
        return ResponseEntity.ok(buildPollPayload(poll, user.getId(), "Vote cast successfully!"));
    }
}

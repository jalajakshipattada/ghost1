package com.ghostcommunity.backend.pub.controller;

import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.pub.payload.PubPayloads.*;
import com.ghostcommunity.backend.pub.service.PubRoomEngine;
import com.ghostcommunity.backend.repository.UserRepository;
import com.ghostcommunity.backend.security.UserDetailsImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;

import java.security.Principal;

/**
 * STOMP WebSocket controller for Ghost Pub movement, isolated proximity/table chats,
 * bartender drinks, rose interactions, dancing, and celebrations.
 * Strictly derives collegeId & userId from the authenticated Principal.
 */
@Controller
@RequiredArgsConstructor
public class PubWebSocketController {

    private final PubRoomEngine roomEngine;
    private final UserRepository userRepository;

    @MessageMapping("/pub/move")
    public void handleMove(Principal principal, @Payload PubMoveDto move) {
        User user = resolveUser(principal);
        if (user == null) return;
        roomEngine.updatePlayerMovement(user.getCollege().getId(), user.getId(), move);
    }

    @MessageMapping("/pub/chat")
    public void handleProximityChat(Principal principal, @Payload PubChatSendDto msg) {
        User user = resolveUser(principal);
        if (user == null) return;
        roomEngine.sendProximityChat(user.getCollege().getId(), user.getId(), msg);
    }

    @MessageMapping("/pub/table/sit")
    public void handleSit(Principal principal, @Payload PubSitRequestDto req) {
        User user = resolveUser(principal);
        if (user == null) return;
        roomEngine.sitAtTable(user.getCollege().getId(), user.getId(), req);
    }

    @MessageMapping("/pub/table/stand")
    public void handleStand(Principal principal) {
        User user = resolveUser(principal);
        if (user == null) return;
        roomEngine.standUp(user.getCollege().getId(), user.getId());
    }

    @MessageMapping("/pub/table/chat")
    public void handleTableChat(Principal principal, @Payload PubChatSendDto msg) {
        User user = resolveUser(principal);
        if (user == null) return;
        roomEngine.sendTableChat(user.getCollege().getId(), user.getId(), msg);
    }

    @MessageMapping("/pub/drink")
    public void handleDrink(Principal principal, @Payload PubDrinkRequestDto req) {
        User user = resolveUser(principal);
        if (user == null) return;
        roomEngine.orderDrink(user.getCollege().getId(), user.getId(), req);
    }

    @MessageMapping("/pub/rose/offer")
    public void handleRoseOffer(Principal principal, @Payload PubRoseOfferRequestDto req) {
        User user = resolveUser(principal);
        if (user == null) return;
        roomEngine.offerRose(user.getCollege().getId(), user.getId(), req);
    }

    @MessageMapping("/pub/rose/respond")
    public void handleRoseRespond(Principal principal, @Payload PubRoseRespondDto req) {
        User user = resolveUser(principal);
        if (user == null) return;
        roomEngine.respondRose(user.getCollege().getId(), user.getId(), req);
    }

    @MessageMapping("/pub/celebrate")
    public void handleCelebrate(Principal principal) {
        User user = resolveUser(principal);
        if (user == null) return;
        roomEngine.triggerCelebration(user.getCollege().getId(), user.getId());
    }

    private User resolveUser(Principal principal) {
        if (!(principal instanceof Authentication auth)
                || !(auth.getPrincipal() instanceof UserDetailsImpl userDetails)) {
            return null;
        }
        User user = userRepository.findByIdWithSectionAndCollege(userDetails.getId())
                .orElseGet(() -> userRepository.findById(userDetails.getId()).orElse(null));
        if (user == null || user.getCollege() == null || user.getCollege().getId() == null) {
            return null;
        }
        return user;
    }
}

package com.zingzing.pharmacy.controller;

import com.zingzing.pharmacy.dto.AssistantDtos.*;
import com.zingzing.pharmacy.dto.OrderDtos.OrderDto;
import com.zingzing.pharmacy.security.AppUserPrincipal;
import com.zingzing.pharmacy.service.assistant.AssistantOrderService;
import com.zingzing.pharmacy.service.assistant.AssistantService;
import com.zingzing.pharmacy.service.assistant.AssistantToolExecutor;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;

/** Pharmacy assistant: chat, engine status and settings, and order confirmation. Signed-in users only. */
@RestController
@RequestMapping("/api/assistant")
public class AssistantController {

    private final AssistantService assistantService;
    private final AssistantOrderService assistantOrderService;

    public AssistantController(AssistantService assistantService, AssistantOrderService assistantOrderService) {
        this.assistantService = assistantService;
        this.assistantOrderService = assistantOrderService;
    }

    @GetMapping("/status")
    public StatusResponse status(@AuthenticationPrincipal AppUserPrincipal principal) {
        return assistantService.status(principal);
    }

    /** Session-only engine settings: the API key is kept in server memory and never echoed back. */
    @PutMapping("/settings")
    public StatusResponse settings(@Valid @RequestBody SettingsRequest request,
                                   @AuthenticationPrincipal AppUserPrincipal principal) {
        return assistantService.updateSettings(request, principal);
    }

    @PostMapping("/chat")
    public ChatResponse chat(@Valid @RequestBody ChatRequest request, @AuthenticationPrincipal AppUserPrincipal principal) {
        return assistantService.chat(request.message(), principal);
    }

    @DeleteMapping("/history")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void clearHistory(@AuthenticationPrincipal AppUserPrincipal principal) {
        assistantService.clearHistory(principal);
    }

    @PostMapping("/orders/{previewId}/confirm")
    @ResponseStatus(HttpStatus.CREATED)
    public ChatResponse confirm(@PathVariable String previewId, @Valid @RequestBody ConfirmOrderRequest request,
                                @AuthenticationPrincipal AppUserPrincipal principal) {
        OrderDto order = assistantOrderService.confirm(previewId, request, principal);
        String reply = "Order " + order.trackingNumber() + " is placed. Total " + AssistantToolExecutor.rupees(order.totalAmount())
                + ". I'll keep tracking it for you.";
        return new ChatResponse(reply, "ACTION", null, List.of(new Card("orderTracking", order)),
                List.of(new Notice("info", "ORDER_PLACED", "Order " + order.trackingNumber() + " placed successfully.")),
                List.of("Track " + order.trackingNumber(), "Show my recent orders"), Instant.now());
    }

    @DeleteMapping("/orders/{previewId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(@PathVariable String previewId, @AuthenticationPrincipal AppUserPrincipal principal) {
        assistantOrderService.cancel(previewId, principal);
    }
}

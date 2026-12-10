package com.zingzing.pharmacy.controller;

import com.zingzing.pharmacy.dto.OrderDtos.OrderDto;
import com.zingzing.pharmacy.dto.OrderDtos.PlaceOrderRequest;
import com.zingzing.pharmacy.dto.OrderDtos.UpdateStatusRequest;
import com.zingzing.pharmacy.dto.OrderSummaryDto;
import com.zingzing.pharmacy.security.AppUserPrincipal;
import com.zingzing.pharmacy.service.OrderService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/orders")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping
    @PreAuthorize("hasRole('USER')")
    @ResponseStatus(HttpStatus.CREATED)
    public OrderDto place(@Valid @RequestBody PlaceOrderRequest request,
                          @AuthenticationPrincipal AppUserPrincipal principal) {
        return orderService.placeOrder(request, principal);
    }

    /** USER: own orders. ADMIN: every order. */
    @GetMapping
    public List<OrderSummaryDto> list(@AuthenticationPrincipal AppUserPrincipal principal) {
        return orderService.list(principal);
    }

    @GetMapping("/{id}")
    public OrderDto get(@PathVariable Long id, @AuthenticationPrincipal AppUserPrincipal principal) {
        return orderService.get(id, principal);
    }

    @GetMapping("/track/{trackingNumber}")
    public OrderDto track(@PathVariable String trackingNumber, @AuthenticationPrincipal AppUserPrincipal principal) {
        return orderService.track(trackingNumber, principal);
    }

    @PatchMapping("/{id}/status")
    @PreAuthorize("hasRole('ADMIN')")
    public OrderDto updateStatus(@PathVariable Long id, @Valid @RequestBody UpdateStatusRequest request,
                                 @AuthenticationPrincipal AppUserPrincipal principal) {
        return orderService.updateStatus(id, request, principal);
    }
}

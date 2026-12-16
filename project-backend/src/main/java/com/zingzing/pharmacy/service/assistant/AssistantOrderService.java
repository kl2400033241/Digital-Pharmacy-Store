package com.zingzing.pharmacy.service.assistant;

import com.zingzing.pharmacy.dto.AssistantDtos.ConfirmOrderRequest;
import com.zingzing.pharmacy.dto.OrderDtos.OrderDto;
import com.zingzing.pharmacy.dto.OrderDtos.OrderItemRequest;
import com.zingzing.pharmacy.dto.OrderDtos.PlaceOrderRequest;
import com.zingzing.pharmacy.exception.ApiException;
import com.zingzing.pharmacy.model.Medicine;
import com.zingzing.pharmacy.repository.MedicineRepository;
import com.zingzing.pharmacy.security.AppUserPrincipal;
import com.zingzing.pharmacy.service.OrderService;
import com.zingzing.pharmacy.service.assistant.AssistantSessionStore.PendingOrder;
import com.zingzing.pharmacy.service.assistant.AssistantSessionStore.Session;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Turns a confirmed assistant preview into a real order. One transaction: the
 * medicine rows are locked, quoted prices and the prescription acknowledgement
 * are re-checked, then the regular atomic checkout creates the order, its items
 * and first tracking entry and decrements stock. Any failure rolls back everything.
 */
@Service
public class AssistantOrderService {

    private final AssistantSessionStore sessions;
    private final MedicineRepository medicineRepository;
    private final OrderService orderService;

    public AssistantOrderService(AssistantSessionStore sessions, MedicineRepository medicineRepository,
                                 OrderService orderService) {
        this.sessions = sessions;
        this.medicineRepository = medicineRepository;
        this.orderService = orderService;
    }

    @Transactional
    public OrderDto confirm(String previewId, ConfirmOrderRequest request, AppUserPrincipal principal) {
        if (principal.isAdmin()) {
            throw ApiException.forbidden("Orders are placed from customer accounts.");
        }
        Session session = sessions.get(principal.getId());
        PendingOrder pending = session.preview(previewId);
        if (pending == null) {
            throw ApiException.conflict("This order preview has expired or was already used. Ask me for a fresh preview.");
        }

        List<Medicine> locked = medicineRepository.findAllByIdForUpdate(pending.quantities().keySet());
        List<String> changed = new ArrayList<>();
        boolean rx = false;
        for (Medicine m : locked) {
            BigDecimal quoted = pending.quotedPrices().get(m.getId());
            if (quoted != null && quoted.compareTo(m.getPrice()) != 0) {
                changed.add(m.getName());
            }
            rx |= m.isPrescriptionRequired();
        }
        if (!changed.isEmpty()) {
            session.removePreview(previewId);
            throw ApiException.conflict("Prices changed since the preview (" + String.join(", ", changed)
                    + "). Ask me again for an updated preview.");
        }
        if (rx && !request.prescriptionAcknowledged()) {
            throw ApiException.badRequest("Please confirm you have a valid prescription for the Rx medicines.");
        }

        List<OrderItemRequest> items = new ArrayList<>();
        for (Map.Entry<Long, Integer> e : pending.quantities().entrySet()) {
            items.add(new OrderItemRequest(e.getKey(), e.getValue()));
        }
        OrderDto order = orderService.placeOrder(new PlaceOrderRequest(items, request.recipientName(),
                request.deliveryAddress(), request.contactPhone(), request.payment(), null), principal);
        session.removePreview(previewId);
        session.addTurn("model", "Placed order " + order.trackingNumber() + " (" + pending.source() + ").");
        return order;
    }

    public void cancel(String previewId, AppUserPrincipal principal) {
        sessions.get(principal.getId()).removePreview(previewId);
    }
}

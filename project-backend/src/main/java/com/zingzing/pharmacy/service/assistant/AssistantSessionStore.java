package com.zingzing.pharmacy.service.assistant;

import com.zingzing.pharmacy.config.AppProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-user assistant state held only in server memory: an optional API key and
 * model choice, a short conversation window and pending order previews. Nothing
 * here is persisted, logged or returned to the client in full; idle sessions expire.
 */
@Component
public class AssistantSessionStore {

    static final int MAX_TURNS = 8;
    static final int MAX_PREVIEWS = 5;
    static final Duration PREVIEW_TTL = Duration.ofMinutes(15);

    public record Turn(String role, String text) {
    }

    /** A quoted order awaiting the customer's confirmation. */
    public record PendingOrder(String id, Map<Long, Integer> quantities, Map<Long, BigDecimal> quotedPrices,
                               String source, Instant expiresAt) {
        boolean expired() {
            return Instant.now().isAfter(expiresAt);
        }
    }

    public static final class Session {
        private String apiKey;
        private String model;
        private String lastEngine;
        private String lastModel;
        private Instant lastSeen = Instant.now();
        private final Deque<Turn> history = new ArrayDeque<>();
        private final Map<String, PendingOrder> previews = new LinkedHashMap<>();

        public synchronized String apiKey() { return apiKey; }
        public synchronized void apiKey(String key) { this.apiKey = key; }
        public synchronized String model() { return model; }
        public synchronized void model(String model) { this.model = model; }
        public synchronized String lastEngine() { return lastEngine; }
        public synchronized String lastModel() { return lastModel; }

        public synchronized void lastEngine(String engine, String model) {
            this.lastEngine = engine;
            this.lastModel = model;
        }

        public synchronized List<Turn> history() {
            return new ArrayList<>(history);
        }

        public synchronized void addTurn(String role, String text) {
            if (text == null || text.isBlank()) {
                return;
            }
            history.addLast(new Turn(role, text.length() > 600 ? text.substring(0, 600) : text));
            while (history.size() > MAX_TURNS) {
                history.removeFirst();
            }
        }

        public synchronized void clearHistory() {
            history.clear();
            previews.clear();
        }

        public synchronized void putPreview(PendingOrder order) {
            previews.values().removeIf(PendingOrder::expired);
            previews.put(order.id(), order);
            Iterator<String> it = previews.keySet().iterator();
            while (previews.size() > MAX_PREVIEWS && it.hasNext()) {
                it.next();
                it.remove();
            }
        }

        public synchronized PendingOrder preview(String id) {
            PendingOrder p = previews.get(id);
            if (p != null && p.expired()) {
                previews.remove(id);
                return null;
            }
            return p;
        }

        public synchronized void removePreview(String id) {
            previews.remove(id);
        }
    }

    private final Map<Long, Session> sessions = new ConcurrentHashMap<>();
    private final Duration idle;

    public AssistantSessionStore(AppProperties properties) {
        int minutes = properties.assistant() == null ? 480 : properties.assistant().sessionIdleMinutes();
        this.idle = Duration.ofMinutes(Math.max(5, minutes));
    }

    public Session get(Long userId) {
        Instant now = Instant.now();
        sessions.values().removeIf(s -> s.lastSeen.plus(idle).isBefore(now));
        Session s = sessions.computeIfAbsent(userId, id -> new Session());
        s.lastSeen = now;
        return s;
    }
}

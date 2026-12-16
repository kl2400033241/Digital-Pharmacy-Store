package com.zingzing.pharmacy.service.prescription;

import com.zingzing.pharmacy.config.AppProperties;
import com.zingzing.pharmacy.exception.ApiException;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Short-lived prescription references, held only in server memory. A reference
 * records who scanned, when, which Rx medicines were recognized and a SHA-256 of
 * the image (never the image itself), so checkout can verify that an order's Rx
 * items came with an uploaded prescription from the same user.
 */
@Component
public class PrescriptionStore {

    private static final int MAX_PER_USER = 10;
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    public record PrescriptionRef(String reference, Long userId, Instant createdAt, Instant expiresAt,
                                  Set<Long> rxMedicineIds, String imageSha256, String engine) {
        boolean expired(Instant now) {
            return now.isAfter(expiresAt);
        }
    }

    private final Map<String, PrescriptionRef> refs = new ConcurrentHashMap<>();
    private final Duration ttl;

    public PrescriptionStore(AppProperties properties) {
        int hours = properties.prescriptions() == null ? 24 : properties.prescriptions().referenceTtlHours();
        this.ttl = Duration.ofHours(Math.max(1, hours));
    }

    public synchronized PrescriptionRef create(Long userId, Set<Long> rxMedicineIds, String imageSha256, String engine) {
        Instant now = Instant.now();
        refs.values().removeIf(r -> r.expired(now));
        List<PrescriptionRef> mine = refs.values().stream().filter(r -> r.userId().equals(userId))
                .sorted(Comparator.comparing(PrescriptionRef::createdAt)).toList();
        for (int i = 0; i <= mine.size() - MAX_PER_USER; i++) {
            refs.remove(mine.get(i).reference());
        }
        String reference;
        do {
            StringBuilder sb = new StringBuilder("RX-");
            for (int i = 0; i < 16; i++) {
                sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
            }
            reference = sb.toString();
        } while (refs.containsKey(reference));
        PrescriptionRef ref = new PrescriptionRef(reference, userId, now, now.plus(ttl), Set.copyOf(rxMedicineIds),
                imageSha256, engine);
        refs.put(reference, ref);
        return ref;
    }

    /** The caller's live reference, or a 400 explaining that the prescription must be uploaded again. */
    public PrescriptionRef require(String reference, Long userId) {
        PrescriptionRef ref = reference == null ? null : refs.get(reference.trim());
        if (ref == null || !ref.userId().equals(userId) || ref.expired(Instant.now())) {
            throw ApiException.badRequest("The prescription reference has expired or is not valid. "
                    + "Upload the prescription again before checkout.");
        }
        return ref;
    }
}

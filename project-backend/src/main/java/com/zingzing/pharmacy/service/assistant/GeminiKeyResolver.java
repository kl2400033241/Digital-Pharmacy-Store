package com.zingzing.pharmacy.service.assistant;

import com.zingzing.pharmacy.config.AppProperties;
import com.zingzing.pharmacy.service.assistant.AssistantSessionStore.Session;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Which Gemini key and model serve a user: the key saved in their in-memory
 * session wins over GEMINI_API_KEY (unless Google rejected it and a shared key exists);
 * the session's model choice wins over GEMINI_MODEL.
 * Shared by the chat assistant and the prescription scanner.
 *
 * <p>It also remembers keys Google rejected (401/403), by SHA-256 hash only, so later
 * chats and scans go straight to Fallback Mode instead of waiting on another refusal.
 * The mark expires after {@link #REJECTION_TTL}, or as soon as a key is saved again
 * in AI Engine Settings, and the key is then tried once more.
 */
@Component
public class GeminiKeyResolver {

    private static final Logger log = LoggerFactory.getLogger(GeminiKeyResolver.class);

    public static final Duration REJECTION_TTL = Duration.ofMinutes(15);

    /** Why Google refused a key. message is the user-facing explanation; reason is Google's code. */
    public record Rejection(String reason, String message, Instant at) {
    }

    private final AssistantSessionStore sessions;
    private final AppProperties.Assistant config;
    private final Map<String, Rejection> rejected = new ConcurrentHashMap<>();
    private Clock clock = Clock.systemUTC();

    public GeminiKeyResolver(AssistantSessionStore sessions, AppProperties properties) {
        this.sessions = sessions;
        this.config = properties.assistant();
        String shared = sharedKey();
        // Worded without "KEY:" / "KEY=" so SecretScrubber leaves the already-masked hint readable.
        if (shared == null) {
            log.info("Shared Gemini key (GEMINI_API_KEY) is not set; built-in assistant unless a user saves a key");
        } else {
            // A real OS/IDE environment variable wins over .env, so name the origin to spot stale keys.
            String os = System.getenv("GEMINI_API_KEY");
            boolean fromOs = os != null && os.trim().equals(shared);
            log.info("Shared Gemini key (GEMINI_API_KEY) is {}, loaded from {}", GeminiClient.keyHint(shared),
                    fromOs ? "the OS / IDE environment" : ".env or application config");
        }
    }

    public String activeKey(Long userId) {
        return activeKey(sessions.get(userId));
    }

    public String preferredModel(Long userId) {
        return preferredModel(sessions.get(userId));
    }

    /**
     * The user's saved key, unless Google rejected it and a shared GEMINI_API_KEY exists:
     * then the shared key serves them instead of dropping straight to Fallback Mode.
     */
    public String activeKey(Session s) {
        String shared = sharedKey();
        if (s.apiKey() != null && (shared == null || rejection(s.apiKey()) == null)) {
            return s.apiKey();
        }
        return shared;
    }

    /** Where {@link #activeKey(Session)} comes from: SESSION, ENVIRONMENT or NONE. */
    public String keySource(Session s) {
        String key = activeKey(s);
        if (key == null) {
            return "NONE";
        }
        return key.equals(s.apiKey()) ? "SESSION" : "ENVIRONMENT";
    }

    private String sharedKey() {
        String env = config == null ? null : config.geminiApiKey();
        return env == null || env.isBlank() ? null : env.trim();
    }

    public String preferredModel(Session s) {
        if (s.model() != null) {
            return s.model();
        }
        String env = config == null ? null : config.geminiModel();
        return GeminiClient.isSupportedModel(env) ? env : GeminiClient.MODELS.get(0);
    }

    // ---------- rejected keys ----------

    public void markRejected(String key, String reason, String message) {
        if (key != null) {
            rejected.put(fingerprint(key), new Rejection(reason, message, clock.instant()));
        }
    }

    /** The recorded rejection while it is still fresh, otherwise null (the key may be tried). */
    public Rejection rejection(String key) {
        if (key == null) {
            return null;
        }
        String id = fingerprint(key);
        Rejection r = rejected.get(id);
        if (r != null && r.at().plus(REJECTION_TTL).isBefore(clock.instant())) {
            rejected.remove(id, r);
            return null;
        }
        return r;
    }

    /** Forget a rejection, e.g. when the user saves the key again after fixing it in AI Studio. */
    public void clearRejection(String key) {
        if (key != null) {
            rejected.remove(fingerprint(key));
        }
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }

    private static String fingerprint(String key) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.trim().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}

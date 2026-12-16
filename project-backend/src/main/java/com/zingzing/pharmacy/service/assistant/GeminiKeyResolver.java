package com.zingzing.pharmacy.service.assistant;

import com.zingzing.pharmacy.config.AppProperties;
import com.zingzing.pharmacy.service.assistant.AssistantSessionStore.Session;
import org.springframework.stereotype.Component;

/**
 * Which Gemini key and model serve a user: the key saved in their in-memory
 * session wins over GEMINI_API_KEY; the session's model choice wins over GEMINI_MODEL.
 * Shared by the chat assistant and the prescription scanner.
 */
@Component
public class GeminiKeyResolver {

    private final AssistantSessionStore sessions;
    private final AppProperties.Assistant config;

    public GeminiKeyResolver(AssistantSessionStore sessions, AppProperties properties) {
        this.sessions = sessions;
        this.config = properties.assistant();
    }

    public String activeKey(Long userId) {
        return activeKey(sessions.get(userId));
    }

    public String preferredModel(Long userId) {
        return preferredModel(sessions.get(userId));
    }

    public String activeKey(Session s) {
        if (s.apiKey() != null) {
            return s.apiKey();
        }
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
}

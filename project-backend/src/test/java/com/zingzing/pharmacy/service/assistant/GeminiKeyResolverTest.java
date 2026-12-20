package com.zingzing.pharmacy.service.assistant;

import com.zingzing.pharmacy.config.AppProperties;
import com.zingzing.pharmacy.service.assistant.AssistantSessionStore.Session;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GeminiKeyResolverTest {

    // Obviously fake fixtures with the right shape; never real keys.
    private static final String SHARED = ("AQ." + "Shared-Fake_Key0000000000000000000000000000000000000000").substring(0, 53);
    private static final String USER = ("AQ." + "UserOwn-Fake_Key000000000000000000000000000000000000000").substring(0, 53);

    private static GeminiKeyResolver resolver(String sharedKey) {
        AppProperties props = new AppProperties(null, null,
                new AppProperties.Assistant(sharedKey, null, null, 20, 0, 60, 60, 90), null, null, null);
        return new GeminiKeyResolver(new AssistantSessionStore(props), props);
    }

    @Test
    void sharedKeyServesUsersWithoutTheirOwn() {
        GeminiKeyResolver keys = resolver(SHARED);
        Session s = new AssistantSessionStore(new AppProperties(null, null, null, null, null, null)).get(1L);
        assertThat(keys.activeKey(s)).isEqualTo(SHARED);
        assertThat(keys.keySource(s)).isEqualTo("ENVIRONMENT");
    }

    @Test
    void savedSessionKeyWinsWhileGoogleAcceptsIt() {
        GeminiKeyResolver keys = resolver(SHARED);
        Session s = new AssistantSessionStore(new AppProperties(null, null, null, null, null, null)).get(1L);
        s.apiKey(USER);
        assertThat(keys.activeKey(s)).isEqualTo(USER);
        assertThat(keys.keySource(s)).isEqualTo("SESSION");
    }

    @Test
    void rejectedSessionKeyFallsBackToSharedKey() {
        GeminiKeyResolver keys = resolver(SHARED);
        Session s = new AssistantSessionStore(new AppProperties(null, null, null, null, null, null)).get(1L);
        s.apiKey(USER);
        keys.markRejected(USER, "ACCESS_TOKEN_TYPE_UNSUPPORTED", "rejected");
        assertThat(keys.activeKey(s)).isEqualTo(SHARED);
        assertThat(keys.keySource(s)).isEqualTo("ENVIRONMENT");
        assertThat(keys.rejection(keys.activeKey(s))).isNull();
    }

    @Test
    void rejectedSessionKeyStaysWhenNoSharedKeyExists() {
        GeminiKeyResolver keys = resolver("");
        Session s = new AssistantSessionStore(new AppProperties(null, null, null, null, null, null)).get(1L);
        s.apiKey(USER);
        keys.markRejected(USER, "API_KEY_INVALID", "rejected");
        assertThat(keys.activeKey(s)).isEqualTo(USER);
        assertThat(keys.keySource(s)).isEqualTo("SESSION");
        assertThat(keys.rejection(USER)).isNotNull();
    }
}

package com.zingzing.pharmacy.mcp;

import com.zingzing.pharmacy.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class McpAccessPolicyTest {

    private static McpAccessPolicy policy(boolean enabled, String token, boolean allowLocal) {
        return new McpAccessPolicy(new AppProperties(
                new AppProperties.Security("", 60, List.of("http://localhost:5173")), null, null, null,
                new AppProperties.Mcp(enabled, token, allowLocal), null));
    }

    private static MockHttpServletRequest from(String address) {
        MockHttpServletRequest r = new MockHttpServletRequest("POST", "/mcp");
        r.setRemoteAddr(address);
        return r;
    }

    @Test
    void withoutATokenOnlyLoopbackClientsAreServed() {
        McpAccessPolicy p = policy(true, "", true);
        assertThat(p.check(from("127.0.0.1")).allowed()).isTrue();
        assertThat(p.check(from("0:0:0:0:0:0:0:1")).allowed()).isTrue();
        assertThat(p.check(from("10.0.0.7")).status()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(p.check(from("192.168.1.20")).allowed()).isFalse();
    }

    @Test
    void productionSettingDisablesTokenlessAccessAndDisabledServerIsHidden() {
        assertThat(policy(true, null, false).check(from("127.0.0.1")).status()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(policy(false, "secret-token", true).check(from("127.0.0.1")).status()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void tokenIsRequiredFromEveryClientWhenConfigured() {
        McpAccessPolicy p = policy(true, "secret-token", true);
        MockHttpServletRequest local = from("127.0.0.1");
        assertThat(p.check(local).status()).isEqualTo(HttpStatus.UNAUTHORIZED);
        MockHttpServletRequest remote = from("203.0.113.9");
        remote.addHeader("Authorization", "bearer secret-token");
        assertThat(p.check(remote).allowed()).isTrue();
        MockHttpServletRequest browser = from("203.0.113.9");
        browser.addHeader("Authorization", "Bearer secret-token");
        browser.addHeader("Origin", "http://localhost:5173");
        assertThat(p.check(browser).allowed()).isTrue();
        browser = from("203.0.113.9");
        browser.addHeader("Authorization", "Bearer secret-token");
        browser.addHeader("Origin", "http://attacker.test");
        assertThat(p.check(browser).status()).isEqualTo(HttpStatus.FORBIDDEN);
    }
}

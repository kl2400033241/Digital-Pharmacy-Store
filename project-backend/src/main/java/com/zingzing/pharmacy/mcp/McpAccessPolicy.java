package com.zingzing.pharmacy.mcp;

import com.zingzing.pharmacy.config.AppProperties;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;

/**
 * Who may call /mcp.
 * <ul>
 *   <li>MCP_ENABLED=false: nobody (404).</li>
 *   <li>MCP_SERVER_TOKEN set: every request needs "Authorization: Bearer &lt;token&gt;" (constant-time check).</li>
 *   <li>No token: loopback clients only, and only while MCP_ALLOW_LOCAL is true; set it to false in
 *       production so the endpoint is disabled until a token is configured.</li>
 * </ul>
 * A browser Origin header must be a local origin or one of the configured CORS origins
 * (protection against DNS rebinding).
 */
@Component
public class McpAccessPolicy {

    public record Decision(boolean allowed, HttpStatus status, String message) {
        static final Decision OK = new Decision(true, HttpStatus.OK, null);
    }

    private final boolean enabled;
    private final byte[] token;
    private final boolean allowLocal;
    private final List<String> allowedOrigins;

    public McpAccessPolicy(AppProperties properties) {
        AppProperties.Mcp mcp = properties.mcp();
        this.enabled = mcp == null || mcp.enabled();
        String t = mcp == null || mcp.token() == null ? "" : mcp.token().trim();
        this.token = t.isEmpty() ? null : t.getBytes(StandardCharsets.UTF_8);
        this.allowLocal = mcp == null || mcp.allowLocalWithoutToken();
        List<String> cors = properties.security() == null ? null : properties.security().corsAllowedOrigins();
        this.allowedOrigins = cors == null ? List.of() : cors.stream().map(o -> o.trim().toLowerCase(Locale.ROOT)).toList();
    }

    public boolean tokenConfigured() {
        return token != null;
    }

    public Decision check(HttpServletRequest request) {
        if (!enabled) {
            return new Decision(false, HttpStatus.NOT_FOUND, "The MCP server is disabled.");
        }
        String origin = request.getHeader("Origin");
        if (origin != null && !origin.isBlank() && !originAllowed(origin)) {
            return new Decision(false, HttpStatus.FORBIDDEN, "Origin not allowed.");
        }
        if (token != null) {
            String header = request.getHeader("Authorization");
            if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
                return new Decision(false, HttpStatus.UNAUTHORIZED, "Missing bearer token.");
            }
            byte[] presented = header.substring(7).trim().getBytes(StandardCharsets.UTF_8);
            return MessageDigest.isEqual(presented, token) ? Decision.OK
                    : new Decision(false, HttpStatus.UNAUTHORIZED, "Invalid bearer token.");
        }
        if (allowLocal && isLoopback(request.getRemoteAddr())) {
            return Decision.OK;
        }
        return new Decision(false, HttpStatus.FORBIDDEN,
                "Set MCP_SERVER_TOKEN to allow remote MCP clients (local access without a token is disabled).");
    }

    private boolean originAllowed(String origin) {
        String o = origin.trim().toLowerCase(Locale.ROOT);
        if (allowedOrigins.contains(o)) {
            return true;
        }
        try {
            String host = URI.create(o).getHost();
            return host != null && (host.equals("localhost") || host.equals("127.0.0.1") || host.equals("[::1]")
                    || host.equals("::1"));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    static boolean isLoopback(String address) {
        if (address == null || address.isBlank()) {
            return false;
        }
        try {
            return InetAddress.getByName(address).isLoopbackAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }
}

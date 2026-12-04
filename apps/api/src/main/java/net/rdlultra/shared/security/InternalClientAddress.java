package net.rdlultra.shared.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.regex.Pattern;

/**
 * Client address for per-client budgets on endpoints the portal calls server-side (the Next server is the remote
 * address of every SSR request, so a per-IP budget would be shared by all visitors). The web server forwards the
 * visitor's address in {@value #CLIENT_IP_HEADER} together with the shared secret {@value #TOKEN_HEADER}
 * ({@code app.public.internal-token}, env / config-tree file {@code PUBLIC_INTERNAL_TOKEN}). The hint is honoured
 * only when the token matches (constant-time); otherwise — and when no token is configured — the remote address is
 * used, so an internet client cannot pick its own budget by sending the header.
 */
@Component
public class InternalClientAddress {

    public static final String CLIENT_IP_HEADER = "X-Ultra-Client-IP";
    public static final String TOKEN_HEADER = "X-Ultra-Internal";

    /** IPv4 / IPv6 literal (no host names, no ports, no lists). */
    private static final Pattern IP = Pattern.compile("[0-9A-Fa-f:.]{2,45}");

    private final byte[] token;

    public InternalClientAddress(@Value("${app.public.internal-token:}") String token) {
        String t = token == null ? "" : token.strip();
        this.token = t.isEmpty() ? null : t.getBytes(StandardCharsets.UTF_8);
    }

    /** The trusted internal caller's hinted client address, or the request's remote address. */
    public String resolve(HttpServletRequest req) {
        String hint = req.getHeader(CLIENT_IP_HEADER);
        if (hint != null && trusted(req.getHeader(TOKEN_HEADER))) {
            String ip = hint.strip();
            if (IP.matcher(ip).matches() && (ip.indexOf('.') >= 0 || ip.indexOf(':') >= 0)) {
                return ip;
            }
        }
        return req.getRemoteAddr();
    }

    /** True when the presented secret equals the configured internal token (constant-time; never without a token). */
    public boolean trusted(String presented) {
        if (token == null || presented == null) {
            return false;
        }
        return MessageDigest.isEqual(token, presented.strip().getBytes(StandardCharsets.UTF_8));
    }
}

package net.rdlultra.identity.internal;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import net.rdlultra.shared.security.UltraPrincipal;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Security review M4: every authenticated request re-checks the account. A session ends when the account is no
 * longer ACTIVE (disabled, erased, deleted) or was authenticated before {@code sessions_valid_from} (password
 * reset or change, MFA reset, disable, erasure). The check runs before authorization, so {@code permits()},
 * {@code /auth/me} and every endpoint see an anonymous caller afterwards. One primary-key lookup per request.
 */
class SessionValidityFilter extends OncePerRequestFilter {

    private final UserAccountRepository users;

    SessionValidityFilter(UserAccountRepository users) {
        this.users = users;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof UltraPrincipal p) {
            HttpSession session = req.getSession(false);
            UserAccount u = users.findById(p.userId()).orElse(null);
            Object at = session == null ? null : session.getAttribute(AuthController.AUTHENTICATED_AT);
            boolean valid = u != null && !u.isDeleted() && u.getStatus() == UserAccount.Status.ACTIVE
                    && (u.getSessionsValidFrom() == null
                    || (at instanceof Number millis && millis.longValue() >= u.getSessionsValidFrom().toEpochMilli()));
            if (!valid) {
                if (session != null) {
                    session.invalidate();
                }
                SecurityContextHolder.clearContext();
            }
        }
        chain.doFilter(req, res);
    }
}

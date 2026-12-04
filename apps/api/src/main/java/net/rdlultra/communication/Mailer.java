package net.rdlultra.communication;

import java.util.Map;

/**
 * Public API: queue a templated e-mail. Delivery is asynchronous through the
 * {@code email_message} outbox, so callers never block on SMTP and messages
 * survive restarts. Values are HTML-escaped when rendered (line breaks become {@code <br>}).
 */
public interface Mailer {

    /** Non-essential categories a recipient may unsubscribe from (service mails have no category). */
    String CATEGORY_ANNOUNCEMENTS = "announcements";
    String CATEGORY_NOTIFICATIONS = "notifications";
    String CATEGORY_DIGEST = "digest";
    String CATEGORY_STATISTICS = "statistics";

    /** Service mail (invitation, password reset, support): never blocked by preferences. */
    void send(String templateCode, String locale, String toAddress, Map<String, String> variables);

    /**
     * Non-essential mail of a category: skipped when the address unsubscribed from the category (or from all),
     * otherwise queued with an unsubscribe link ({@code {{unsubscribe}}} variable, footer and List-Unsubscribe).
     *
     * @return true when queued
     */
    boolean sendNonEssential(String category, String templateCode, String locale, String toAddress,
                             Map<String, String> variables);
}

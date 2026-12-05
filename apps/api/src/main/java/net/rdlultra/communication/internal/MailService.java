package net.rdlultra.communication.internal;

import jakarta.mail.internet.MimeMessage;
import net.rdlultra.communication.Mailer;
import net.rdlultra.platform.InstitutionInfo;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.Locales;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

@Service
class MailService implements Mailer {

    private static final Logger log = LoggerFactory.getLogger(MailService.class);
    private static final Pattern VAR = Pattern.compile("\\{\\{\\s*([a-zA-Z0-9_]+)\\s*}}");
    private static final Map<String, String> UNSUBSCRIBE_LABEL = Map.of(
            Locales.TR, "Bu tür iletileri almak istemiyorsanız aboneliğinizi sonlandırabilirsiniz",
            Locales.EN, "If you no longer wish to receive messages of this kind, you can unsubscribe",
            Locales.AZ, "Bu növ məktubları almaq istəmirsinizsə, abunəlikdən çıxa bilərsiniz");

    private final EmailTemplateRepository templates;
    private final EmailMessageRepository messages;
    private final EmailPreferences preferences;
    private final MailTransport transport;
    private final Clock clock;
    private final InstitutionInfo institution;

    MailService(EmailTemplateRepository templates, EmailMessageRepository messages, EmailPreferences preferences,
                MailTransport transport, Clock clock, InstitutionInfo institution) {
        this.templates = templates;
        this.messages = messages;
        this.preferences = preferences;
        this.transport = transport;
        this.clock = clock;
        this.institution = institution;
    }

    @Override
    @Transactional
    public void send(String templateCode, String locale, String toAddress, Map<String, String> variables) {
        String loc = Locales.normalize(locale);
        EmailTemplate t = template(templateCode, loc);
        messages.save(new EmailMessage(toAddress, subject(t.getSubject(), vars(variables, loc)),
                render(t.getBodyHtml(), vars(variables, loc), true), render(t.getBodyText(), vars(variables, loc), false),
                templateCode, Instant.now(clock)));
    }

    @Override
    @Transactional
    public boolean sendNonEssential(String category, String templateCode, String locale, String toAddress,
                                    Map<String, String> variables) {
        if (!EmailPreferences.isCategory(category) || EmailPreferences.ALL.equals(category)) {
            throw new IllegalArgumentException("Unknown mail category: " + category);
        }
        if (preferences.isUnsubscribed(toAddress, category)) {
            return false;
        }
        String loc = Locales.normalize(locale);
        EmailTemplate t = template(templateCode, loc);
        queue(toAddress, loc, category, null, t.getSubject(), t.getBodyHtml(), t.getBodyText(), variables, templateCode);
        return true;
    }

    /**
     * Queues a non-essential message from raw (already localised) templates: used by campaigns. The caller has
     * checked the preference. Adds the unsubscribe footer and header.
     */
    @Transactional
    UUID queue(String toAddress, String locale, String category, UUID campaignId, String subjectTpl, String htmlTpl,
               String textTpl, Map<String, String> variables, String templateCode) {
        String unsubscribe = preferences.unsubscribeUrl(toAddress, category, locale);
        Map<String, String> v = vars(variables, locale);
        v.put("unsubscribe", unsubscribe);
        String label = UNSUBSCRIBE_LABEL.getOrDefault(locale, UNSUBSCRIBE_LABEL.get(Locales.EN));
        String html = render(htmlTpl, v, true) + "<hr><p style=\"font-size:12px;color:#666\">"
                + HtmlUtils.htmlEscape(label) + ": <a href=\"" + HtmlUtils.htmlEscape(unsubscribe) + "\">"
                + HtmlUtils.htmlEscape(unsubscribe) + "</a></p>";
        String text = render(textTpl, v, false) + "\n\n--\n" + label + ": " + unsubscribe;
        EmailMessage m = new EmailMessage(toAddress, subject(subjectTpl, v), html, text, templateCode, Instant.now(clock))
                .nonEssential(category, campaignId, unsubscribe);
        messages.save(m);
        return m.getId();
    }

    /** Renders a test message of raw templates to one address (campaign test send to self). */
    @Transactional
    UUID queueTest(String toAddress, String locale, String subjectTpl, String htmlTpl, String textTpl,
                   Map<String, String> variables) {
        Map<String, String> v = vars(variables, locale);
        v.put("unsubscribe", "#");
        EmailMessage m = new EmailMessage(toAddress, "[TEST] " + subject(subjectTpl, v), render(htmlTpl, v, true),
                render(textTpl, v, false), "campaign.test", Instant.now(clock));
        messages.save(m);
        return m.getId();
    }

    private EmailTemplate template(String templateCode, String loc) {
        return templates.find(templateCode, loc)
                .or(() -> templates.find(templateCode, Locales.EN))
                .or(() -> templates.find(templateCode, Locales.TR))
                .orElseThrow(() -> new DomainException.NotFound("EmailTemplate", templateCode + "/" + loc));
    }

    private Map<String, String> vars(Map<String, String> variables, String loc) {
        Map<String, String> vars = new java.util.HashMap<>(variables);
        vars.putIfAbsent("institution", institution.current().map(i -> i.displayName(loc)).orElse("RDL Ultra"));
        return vars;
    }

    /**
     * Security review (mail subject CR/LF): a subject is one header line — line breaks and other control characters
     * from variables (names, titles) are replaced by spaces so no header can be injected.
     */
    static String subject(String template, Map<String, String> vars) {
        return render(template, vars, false).replaceAll("[\\p{Cntrl}\\x{2028}\\x{2029}]+", " ").strip();
    }

    static String render(String template, Map<String, String> vars, boolean html) {
        Matcher m = VAR.matcher(template);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String v = vars.getOrDefault(m.group(1), "");
            v = v == null ? "" : v;
            m.appendReplacement(out, Matcher.quoteReplacement(html ? HtmlUtils.htmlEscape(v).replace("\n", "<br>") : v));
        }
        m.appendTail(out);
        return out.toString();
    }

    @Scheduled(fixedDelayString = "PT15S")
    @SchedulerLock(name = "mail-dispatch", lockAtMostFor = "PT2M")
    @Transactional
    public void dispatchDue() {
        JavaMailSenderImpl sender = transport.sender();
        if (sender == null) {
            return; // no SMTP server configured yet (Sistem → Yapılandırma): messages stay queued
        }
        String from = transport.from();
        Instant now = Instant.now(clock);
        List<EmailMessage> due = messages.findDue(now, PageRequest.of(0, 50));
        for (EmailMessage msg : due) {
            try {
                MimeMessage mime = sender.createMimeMessage();
                MimeMessageHelper h = new MimeMessageHelper(mime, true, "UTF-8");
                h.setFrom(from);
                h.setTo(msg.getToAddress());
                h.setSubject(msg.getSubject().replaceAll("[\\r\\n]+", " "));
                h.setText(msg.getBodyText(), msg.getBodyHtml());
                if (msg.getListUnsubscribe() != null) {
                    mime.setHeader("List-Unsubscribe", msg.getListUnsubscribe());
                }
                sender.send(mime);
                msg.markSent(now);
            } catch (Exception e) {
                log.warn("Mail delivery failed for {}: {}", msg.getId(), e.getMessage());
                msg.markFailed(e.getMessage(), now);
            }
        }
    }
}

package net.rdlultra.communication.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import net.rdlultra.shared.domain.BaseEntity;

@Entity
@Table(name = "email_template")
class EmailTemplate extends BaseEntity {

    @Column(nullable = false)
    private String code;

    @Column(nullable = false)
    private String locale;

    @Column(nullable = false)
    private String subject;

    @Column(name = "body_html", nullable = false)
    private String bodyHtml;

    @Column(name = "body_text", nullable = false)
    private String bodyText;

    protected EmailTemplate() {
    }

    EmailTemplate(String code, String locale, String subject, String bodyHtml, String bodyText) {
        this.code = code;
        this.locale = locale;
        update(subject, bodyHtml, bodyText);
    }

    void update(String subject, String bodyHtml, String bodyText) {
        this.subject = subject;
        this.bodyHtml = bodyHtml;
        this.bodyText = bodyText;
    }

    String getCode() {
        return code;
    }

    String getLocale() {
        return locale;
    }

    String getSubject() {
        return subject;
    }

    String getBodyHtml() {
        return bodyHtml;
    }

    String getBodyText() {
        return bodyText;
    }
}

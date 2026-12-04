-- F8 communication: bulk e-mail campaigns, unsubscribe preferences for non-essential categories.
-- Service mails (password reset, invitation, support) never carry a category and are never blocked.

ALTER TABLE email_message
    ADD COLUMN category         varchar(32),
    ADD COLUMN campaign_id      uuid,
    ADD COLUMN list_unsubscribe varchar(600);
CREATE INDEX ix_email_message_campaign ON email_message (campaign_id) WHERE campaign_id IS NOT NULL;

-- Unsubscribed categories per address (works without an account: link in every non-essential mail).
CREATE TABLE email_preference (
    email        varchar(320) PRIMARY KEY,           -- lower-case
    unsubscribed text[]       NOT NULL DEFAULT '{}', -- category codes, or 'all' (every non-essential category)
    updated_at   timestamptz  NOT NULL
);

CREATE TABLE email_campaign (
    id               uuid PRIMARY KEY,
    version          bigint       NOT NULL DEFAULT 0,
    created_at       timestamptz  NOT NULL,
    created_by       uuid,
    updated_at       timestamptz  NOT NULL,
    updated_by       uuid,
    deleted_at       timestamptz,
    name             varchar(200) NOT NULL,
    category         varchar(32)  NOT NULL DEFAULT 'announcements',
    subject          jsonb        NOT NULL,
    body_text        jsonb        NOT NULL,
    body_html        jsonb,
    audience         jsonb        NOT NULL,
    status           varchar(12)  NOT NULL CHECK (status IN ('DRAFT', 'SCHEDULED', 'SENDING', 'SENT', 'CANCELLED')),
    rate_per_minute  int CHECK (rate_per_minute BETWEEN 1 AND 10000),
    scheduled_at     timestamptz,
    started_at       timestamptz,
    finished_at      timestamptz,
    recipients_total int
);
CREATE INDEX ix_email_campaign_due ON email_campaign (scheduled_at) WHERE status IN ('SCHEDULED', 'SENDING');

CREATE TABLE email_campaign_recipient (
    id           uuid PRIMARY KEY,
    campaign_id  uuid         NOT NULL REFERENCES email_campaign (id),
    person_id    uuid,
    user_id      uuid,
    email        varchar(320) NOT NULL,
    locale       varchar(5)   NOT NULL,
    given_name   varchar(200),
    family_name  varchar(200),
    status       varchar(12)  NOT NULL CHECK (status IN ('PENDING', 'QUEUED', 'SKIPPED', 'CANCELLED')),
    message_id   uuid,
    queued_at    timestamptz,
    created_at   timestamptz  NOT NULL
);
CREATE UNIQUE INDEX ux_campaign_recipient_email ON email_campaign_recipient (campaign_id, lower(email));
CREATE INDEX ix_campaign_recipient_pending ON email_campaign_recipient (campaign_id, status);
CREATE INDEX ix_campaign_recipient_queued ON email_campaign_recipient (campaign_id, queued_at) WHERE queued_at IS NOT NULL;

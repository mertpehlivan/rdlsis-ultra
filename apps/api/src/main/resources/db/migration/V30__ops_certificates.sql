-- O6 (kurulum-yonetimi §5.3): result of the last certificate check of the served TLS certificates (agent cert.status),
-- made daily by the API (expiry notifications at 30/14/7/1 days, de-duplicated in the notification centre) and on
-- demand from Sistem → Sertifika. Never holds a private key: the uploaded key of TLS mode "custom" stays on the host.
CREATE TABLE ops_cert_state (
    id             smallint     PRIMARY KEY CHECK (id = 1),
    last_check_at  timestamptz,
    last_result    jsonb,
    last_error     text,
    updated_at     timestamptz  NOT NULL
);
INSERT INTO ops_cert_state (id, updated_at) VALUES (1, now());

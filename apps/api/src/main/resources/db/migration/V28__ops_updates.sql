-- Updates (kurulum-yonetimi.md §6, §11 O5; agent-protocol.md §5 update.check / update.run / update.rollback).
-- The host agent verifies and runs releases; the API keeps the institution's choices (release channel, maintenance
-- window, optional patch-level auto-update) and the updates scheduled into the window by an administrator.

-- Settings (single row). The maintenance window is a weekly slot in the institution's time zone: ISO day of week
-- (1 = Monday … 7 = Sunday), local start time and length. auto_update (default off) installs patch releases (x.y.Z)
-- only, only inside the window. last_check_* is the API's view of the last daily check (the agent keeps the release
-- manifests); notified_version suppresses repeated "update available" notifications for the same release.
CREATE TABLE ops_update_settings (
    id                 smallint     PRIMARY KEY CHECK (id = 1),
    channel            varchar(8)   NOT NULL DEFAULT 'stable' CHECK (channel IN ('stable', 'lts')),
    auto_update        boolean      NOT NULL DEFAULT false,
    window_day         smallint     NOT NULL DEFAULT 7 CHECK (window_day BETWEEN 1 AND 7),
    window_start       time         NOT NULL DEFAULT '03:00',
    window_minutes     integer      NOT NULL DEFAULT 120 CHECK (window_minutes BETWEEN 30 AND 360),
    time_zone          varchar(64)  NOT NULL DEFAULT 'Europe/Istanbul',
    last_check_at      timestamptz,
    last_check_error   varchar(64),
    latest_version     varchar(32),
    latest_eligible    boolean,
    notified_version   varchar(32),
    updated_at         timestamptz  NOT NULL,
    updated_by         uuid         REFERENCES user_account (id)
);
INSERT INTO ops_update_settings (id, updated_at) VALUES (1, now());

-- An update an administrator scheduled into the next maintenance window. The API's scheduler starts it as a system
-- job (ops_job origin 'schedule', requested_by = the administrator) once the window opens; until then it can be
-- cancelled. A window that passed without a start (API down for the whole window) ends as MISSED.
CREATE TABLE ops_update_schedule (
    id            uuid          PRIMARY KEY,
    version       varchar(32)   NOT NULL,
    window_start  timestamptz   NOT NULL,
    window_end    timestamptz   NOT NULL,
    state         varchar(12)   NOT NULL CHECK (state IN ('SCHEDULED', 'STARTED', 'CANCELLED', 'MISSED')),
    reason        varchar(1000) NOT NULL,
    requested_by  uuid          NOT NULL REFERENCES user_account (id),
    requested_at  timestamptz   NOT NULL,
    cancelled_by  uuid          REFERENCES user_account (id),
    cancelled_at  timestamptz,
    cancel_reason varchar(1000),
    job_id        uuid          REFERENCES ops_job (id),
    updated_at    timestamptz   NOT NULL,
    CONSTRAINT ops_update_schedule_window CHECK (window_end > window_start)
);
-- at most one update waits for the window
CREATE UNIQUE INDEX ux_ops_update_schedule_pending ON ops_update_schedule ((true)) WHERE state = 'SCHEDULED';
CREATE INDEX ix_ops_update_schedule_requested ON ops_update_schedule (requested_at DESC);

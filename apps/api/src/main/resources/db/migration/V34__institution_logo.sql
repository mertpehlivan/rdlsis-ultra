-- Institution logo (K8: runtime branding, editable from the admin panel). Stored in the database so backups,
-- PITR and the migration package carry it with no extra volume. institution_settings.logo_object_key holds the
-- SHA-256 of the active logo; only the active logo is kept.
create table institution_logo (
    sha256       char(64)    primary key,
    content_type varchar(40) not null check (content_type in ('image/png', 'image/jpeg', 'image/webp', 'image/svg+xml')),
    bytes        bytea       not null check (octet_length(bytes) between 1 and 524288),
    created_at   timestamptz not null default now()
);

-- Researcher profile photo, one per person. Like the institution logo the bytes live in the database (no object
-- store is required); person.photo_object_key holds the SHA-256 of the current photo (cache version, "has photo").
create table person_photo (
    person_id    uuid primary key references person (id) on delete cascade,
    sha256       char(64)    not null,
    content_type varchar(32) not null check (content_type in ('image/png', 'image/jpeg', 'image/webp')),
    bytes        bytea       not null check (octet_length(bytes) between 1 and 1048576),
    created_at   timestamptz not null default now()
);

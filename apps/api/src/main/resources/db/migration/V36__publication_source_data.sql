-- Editable source data (MAW payload values a researcher may correct or enter by hand).
--
-- Effective values stay in the existing tables (publication_identifier, publication_source_metric,
-- publication_quartile, publication_index, publication.fwci/...), so statistics read corrections without change.
-- Which values were corrected is recorded in publication.field_provenance (keys such as "citations.WOS",
-- "quartile.JCR", "id.wos", "indexes", "fwci"); a MAW re-sync keeps those. The last MAW payload is kept here so a
-- correction can be reverted to the source value.
CREATE TABLE publication_maw_snapshot (
    publication_id uuid PRIMARY KEY REFERENCES publication (id) ON DELETE CASCADE,
    payload        jsonb       NOT NULL,
    synced_at      timestamptz NOT NULL
);

-- Index membership curated in the source-data editor replaces the MAW-reported rows ("EDITED"); the form's own
-- index claims stay "MANUAL". Statistics count a work once per index whatever the row source.
ALTER TABLE publication_index DROP CONSTRAINT IF EXISTS publication_index_source_check;
ALTER TABLE publication_index
    ADD CONSTRAINT publication_index_source_check CHECK (source IN ('MAW', 'MANUAL', 'EDITED'));

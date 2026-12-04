-- Index membership provenance: MAW-reported rows vs manual claims from the publication form ("Tarandığı dizinler").
-- A MAW re-sync replaces only MAW rows; a form save replaces only MANUAL rows. Both may carry the same code.
ALTER TABLE publication_index
    ADD COLUMN source varchar(8) NOT NULL DEFAULT 'MAW' CHECK (source IN ('MAW', 'MANUAL'));
ALTER TABLE publication_index DROP CONSTRAINT publication_index_pkey;
ALTER TABLE publication_index ADD PRIMARY KEY (publication_id, index_code, source);

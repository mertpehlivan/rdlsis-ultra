-- Total number of authors as reported by the source (MAW author_count), including external authors.
-- Author lists of 100+ author WoS records are truncated, so fractional counting must not use the
-- length of publication_contributor (istatistik.md §2.3, maw-metrik-semantigi §5).
ALTER TABLE publication ADD COLUMN author_count int CHECK (author_count IS NULL OR author_count > 0);

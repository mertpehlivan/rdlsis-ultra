-- Citations of a work by the categories of the academic incentive regulation (Akademik Teşvik Ödeneği Yönetmeliği,
-- Faaliyet Hesaplama Tablosu, ATIF): counted per calendar year in which the citing work appeared, by the kind of
-- citing work. Self-citations are not counted. MAW does not deliver this breakdown, so values are entered by the
-- researcher (or a manager on their behalf) in the source-data editor and marked under the provenance key
-- "incentive_citations". Ultra stores the raw counts only; it does not compute incentive scores (PLAN K19).
CREATE TABLE publication_incentive_citation (
    publication_id uuid        NOT NULL REFERENCES publication (id) ON DELETE CASCADE,
    year           smallint    NOT NULL CHECK (year BETWEEN 1900 AND 2100),
    category       varchar(32) NOT NULL CHECK (category IN ('WOS_JOURNAL', 'FIELD_INDEX_JOURNAL', 'OTHER_INTL_JOURNAL',
                                                            'ULAKBIM_JOURNAL', 'INTL_BOOK', 'NATIONAL_BOOK')),
    citations      int         NOT NULL CHECK (citations > 0),
    PRIMARY KEY (publication_id, year, category)
);

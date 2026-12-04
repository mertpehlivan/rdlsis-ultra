-- COAR resource types for the V7 publication_type codes that V10 left without one (katalog.md §6 item 7).
-- Merge only: an existing meta.coar (V10 or an administrator's edit) is never overwritten. Short form "c_xxxx"
-- as in V10; OAI-PMH / JSON-LD prefix http://purl.org/coar/resource_type/. COAR has no corrigendum or
-- translation type, so those get c_1843 (other) as the catalogue rule says when unsure.
UPDATE ref_item SET meta = coalesce(meta, '{}'::jsonb) || jsonb_build_object('coar', v.coar)
FROM (VALUES ('core:article', 'c_6501'), ('core:review', 'c_dcae04bc'), ('core:conference_paper', 'c_5794'),
             ('core:book', 'c_2f33'), ('core:book_chapter', 'c_3248'), ('core:edited_book', 'c_2f33'),
             ('core:editorial', 'c_b239'), ('core:letter', 'c_545b'), ('core:corrigendum', 'c_1843'),
             ('core:dataset', 'c_ddb1'), ('core:preprint', 'c_816b'), ('core:thesis', 'c_46ec'),
             ('core:report', 'c_93fc'), ('core:encyclopedia_entry', 'c_3248'), ('core:translation', 'c_1843'),
             ('core:poster', 'c_6670'), ('core:software', 'c_5ce6'), ('core:other', 'c_1843')) AS v(code, coar)
WHERE ref_item.list_code = 'publication_type' AND ref_item.code = v.code
  AND (ref_item.meta IS NULL OR NOT ref_item.meta ? 'coar' OR coalesce(ref_item.meta ->> 'coar', '') = '');

-- The index field's help in the shipped publication forms said journal quartiles cannot be entered; the
-- source-data section (V36) now lets researchers correct or enter quartiles, citation counts and other metrics.
-- Only forms still carrying the shipped wording are changed; help text an administrator edited stays as it is.
-- Presentation text only: no field, rule or stored record value changes.
UPDATE form_definition
SET schema = replace(replace(replace(schema::text,
        'Yalnız kaynak veri tabanlarında görünmeyen dizin bilgisini beyan edin. Dergi çeyrek dilimleri (Q) girilmez; metrikler kaynak veri tabanlarından alınır.',
        'Yalnız kaynak veri tabanlarında görünmeyen dizin bilgisini beyan edin. Dergi çeyrek dilimleri, atıf sayıları ve diğer metrikler aşağıdaki «Kaynak verileri» bölümünde düzeltilir ya da elle girilir.'),
        'Declare only index coverage that the source databases do not show. Journal quartiles are not entered here; metrics are taken from the source databases.',
        'Declare only index coverage that the source databases do not show. Journal quartiles, citation counts and other metrics are corrected or entered by hand in the Source data section below.'),
        'Yalnız mənbə bazalarında görünməyən indeks məlumatını bəyan edin. Jurnal kvartilləri burada daxil edilmir; metriklər mənbə bazalarından götürülür.',
        'Yalnız mənbə bazalarında görünməyən indeks məlumatını bəyan edin. Jurnal kvartilləri, istinad sayları və digər metriklər aşağıdakı «Mənbə məlumatları» bölməsində düzəldilir və ya əl ilə daxil edilir.')::jsonb
WHERE record_type_code IN ('core:book', 'core:book_chapter', 'core:bulletin', 'core:conference_paper', 'core:corrigendum', 'core:dataset', 'core:editorial_material', 'core:journal_article', 'core:letter', 'core:preprint', 'core:report')
  AND schema::text LIKE '%Yalnız kaynak veri tabanlarında görünmeyen dizin bilgisini beyan edin. Dergi çeyrek dilimleri (Q) girilmez; metrikler kaynak veri tabanlarından alınır.%';

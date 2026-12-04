package net.rdlultra.migrate.support;

import net.rdlultra.migrate.Json;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Test stand-in for what Ultra does at setup: CatalogInstaller (catalog/forms + catalog/reference,
 * published schema version 1) and IsoCatalogSeeder (ISO 3166 countries, ISO 639-1 languages from
 * the JDK). Insert-only, like the originals. The migration tool itself never installs the
 * catalogue — it requires it (preflight).
 */
public final class CatalogInstall {

    private CatalogInstall() {
    }

    public static void install(Connection c, Path catalog, String region) throws Exception {
        for (String dir : List.of("core", region)) {
            for (Path p : files(catalog.resolve("reference").resolve(dir))) {
                Map<String, Object> l = Json.read(p);
                exec(c, "insert into ref_list (code, name, hierarchical, system_list) values (?, ?::jsonb, ?, false) on conflict (code) do nothing",
                        l.get("code"), Json.write(l.get("name")), Boolean.TRUE.equals(l.get("hierarchical")));
                for (Object o : Json.list(l.get("items"))) {
                    Map<String, Object> i = Json.cast(o);
                    exec(c, """
                            insert into ref_item (id, created_at, updated_at, list_code, code, parent_code, sort_order, active, region, labels, meta)
                            select gen_random_uuid(), now(), now(), ?, ?, ?, ?, true, ?, ?::jsonb, ?::jsonb
                            where not exists (select 1 from ref_item where list_code = ? and code = ? and deleted_at is null)""",
                            l.get("code"), i.get("code"), i.get("parentCode"), i.get("sortOrder") == null ? 0 : ((Number) i.get("sortOrder")).intValue(),
                            i.get("region"), Json.write(i.get("labels")), Json.write(i.get("meta") == null ? Map.of() : i.get("meta")),
                            l.get("code"), i.get("code"));
                }
            }
            for (Path p : files(catalog.resolve("forms").resolve(dir))) {
                Map<String, Object> f = Json.read(p);
                exec(c, """
                        insert into record_type (id, created_at, updated_at, code, core_kind, group_code, name, description, sort_order, active,
                          card_template, yoksis_mapping, region, source_mapping)
                        values (gen_random_uuid(), now(), now(), ?, ?, ?, ?::jsonb, ?::jsonb, ?, true, ?::jsonb, ?::jsonb, ?, ?::jsonb)""",
                        f.get("code"), f.get("coreKind"), f.get("groupCode"), Json.write(f.get("name")), Json.write(f.get("description")),
                        f.get("sortOrder") == null ? 0 : ((Number) f.get("sortOrder")).intValue(),
                        Json.write(f.get("cardTemplate") == null ? Map.of() : f.get("cardTemplate")),
                        Json.write(f.get("yoksisMapping") == null ? Map.of() : f.get("yoksisMapping")), f.get("region"),
                        Json.write(f.get("sourceMapping") == null ? Map.of() : f.get("sourceMapping")));
                exec(c, """
                        insert into form_definition (id, created_at, updated_at, record_type_code, schema_version, status, schema, change_note, published_at)
                        values (gen_random_uuid(), now(), now(), ?, 1, 'PUBLISHED', ?::jsonb, 'Default catalogue', now())""",
                        f.get("code"), Json.write(f.get("schema")));
            }
        }
        for (String cc : Locale.getISOCountries()) {
            Locale l = Locale.of("", cc);
            exec(c, """
                    insert into ref_item (id, created_at, updated_at, list_code, code, sort_order, labels, meta)
                    select gen_random_uuid(), now(), now(), 'country', ?, 0, ?::jsonb, '{}'::jsonb
                    where not exists (select 1 from ref_item where list_code = 'country' and code = ?)""", cc,
                    Json.write(Map.of("tr", l.getDisplayCountry(Locale.of("tr")), "en", l.getDisplayCountry(Locale.ENGLISH),
                            "az", l.getDisplayCountry(Locale.of("az")))), cc);
        }
        for (String code : Locale.getISOLanguages()) {
            Locale l = Locale.of(code);
            if (l.getDisplayLanguage(Locale.ENGLISH).equals(code)) {
                continue;
            }
            exec(c, """
                    insert into ref_item (id, created_at, updated_at, list_code, code, sort_order, labels, meta)
                    select gen_random_uuid(), now(), now(), 'language', ?, 0, ?::jsonb, '{}'::jsonb
                    where not exists (select 1 from ref_item where list_code = 'language' and code = ?)""", code,
                    Json.write(Map.of("tr", l.getDisplayLanguage(Locale.of("tr")), "en", l.getDisplayLanguage(Locale.ENGLISH),
                            "az", l.getDisplayLanguage(Locale.of("az")))), code);
        }
    }

    private static List<Path> files(Path dir) throws Exception {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> p.toString().endsWith(".json")).sorted().toList();
        }
    }

    private static void exec(Connection c, String sql, Object... args) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }
}

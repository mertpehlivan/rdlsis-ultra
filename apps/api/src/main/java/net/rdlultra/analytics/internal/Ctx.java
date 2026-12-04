package net.rdlultra.analytics.internal;

import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Execution context of one metric evaluation. Built by the query engine only, after scope and
 * data-class enforcement; metric classes never see the raw request or the session.
 */
final class Ctx {

    /** Live fact tables or the frozen snapshot of a period. */
    record Tables(UUID snapshot) {

        String t(String name) {
            return snapshot == null ? "f_" + name
                    : "(SELECT * FROM s_" + name + " WHERE snapshot_id = " + Sql.uuid(snapshot) + ")";
        }
    }

    /**
     * Enforced unit scope. {@code institution} = no restriction; otherwise {@code paths} are the scope roots
     * (ltree, descendants included). {@code parentPath} is the node whose children form the "unit" buckets
     * (null = bucket by the scope roots themselves).
     */
    record Scope(boolean institution, List<String> paths, String parentPath, boolean outOfScope, boolean named) {

        String condition(String pathExpr) {
            if (institution) {
                return "";
            }
            return " AND " + pathExpr + " <@ " + Sql.ltreeArray(paths);
        }
    }

    final JdbcTemplate jdbc;
    final Tables tables;
    final QuerySpec q;
    final Scope scope;
    final AnalyticsSettings.Values settings;
    final String locale;
    final LocalDate today;
    /** Public statistics: only public + approved records (istatistik.md §4.17). */
    final boolean publicOnly;
    final int k;

    Ctx(JdbcTemplate jdbc, Tables tables, QuerySpec q, Scope scope, AnalyticsSettings.Values settings, String locale,
        LocalDate today, boolean publicOnly, int k) {
        this.jdbc = jdbc;
        this.tables = tables;
        this.q = q;
        this.scope = scope;
        this.settings = settings;
        this.locale = locale;
        this.today = today;
        this.publicOnly = publicOnly;
        this.k = k;
    }

    String t(String name) {
        return tables.t(name);
    }

    QuerySpec.Filters f() {
        return q.filters();
    }

    QuerySpec.Options o() {
        return q.options();
    }

    Ctx with(QuerySpec spec) {
        return new Ctx(jdbc, tables, spec, scope, settings, locale, today, publicOnly, k);
    }

    Ctx with(Scope s) {
        return new Ctx(jdbc, tables, q, s, settings, locale, today, publicOnly, k);
    }

    int currentYear() {
        return today.getYear();
    }

    /** Year range of the request; defaults to the current year. */
    int yearFrom() {
        return f().yearFrom() == null ? currentYear() : f().yearFrom();
    }

    int yearTo() {
        return f().yearTo() == null ? currentYear() : f().yearTo();
    }
}

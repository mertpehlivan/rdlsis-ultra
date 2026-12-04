# migrate-rdlsis

rdl-sis → RDL Ultra migration tool (PLAN F7, §17). Mapping tables, decisions and known gaps:
[`docs/spec/goc.md`](../../docs/spec/goc.md).

- The rdl-sis database is opened **read-only** (JDBC read-only + `default_transaction_read_only = on`,
  verified before use). The tool never writes to rdl-sis.
- The Ultra database must already be migrated by Ultra's Flyway **and** have the default catalogue
  installed (setup wizard / `POST /api/v1/admin/forms/catalog/install?region=TR|AZ`). `plan` and
  `migrate` stop with a preflight error otherwise.
- All bookkeeping lives in the separate schema `migrate_rdlsis` of the Ultra database
  (`run`, `migration_map`, `issue`, `code_map`). Drop it after cut-over.

## Build

Java 21 + Maven. No dependency on `apps/api` (Ultra's rules the tool needs — slug/fold, identifier
checksums, form validation, core-column mapping — are ported and marked as such in the code).

```bash
mvn -B -q package -DskipTests        # target/migrate-rdlsis-0.1.0-SNAPSHOT.jar + target/lib/
java -jar target/migrate-rdlsis-0.1.0-SNAPSHOT.jar help
```

## Connections

| Variable | Flag | Meaning |
|---|---|---|
| `RDLSIS_JDBC_URL` | `--source-url` | rdl-sis PostgreSQL, e.g. `jdbc:postgresql://db:5432/rdlsis` |
| `RDLSIS_JDBC_USER` / `RDLSIS_JDBC_PASSWORD` | `--source-user` / `--source-password` | a read-only role is recommended |
| `ULTRA_JDBC_URL` | `--target-url` | Ultra PostgreSQL |
| `ULTRA_JDBC_USER` / `ULTRA_JDBC_PASSWORD` | `--target-user` / `--target-password` | needs DML on Ultra tables + `CREATE` on the database (schema `migrate_rdlsis`) |
| `ULTRA_CATALOG_DIR` | `--catalog` | Ultra's `catalog/` directory (default `../../catalog`) |
| `ANON_SALT` | `--anon-salt` | secret (≥ 16 chars) for `extract --anonymise` |

Other options: `--out <dir>` (default `./out`), `--locale tr|en|az` (original language of migrated
free text, default `tr`), `--passwords keep|invite`, `--migration-date YYYY-MM-DD` (effective date of
unit merges), `--mapping overrides.json`, `--baseline-skew-hours 24`.

## Commands

### `extract --anonymise`

```bash
ANON_SALT='…secret…' RDLSIS_JDBC_URL=… java -jar target/migrate-rdlsis-*.jar extract --anonymise
```

Writes `out/extract/rdlsis-anon.sql` — INSERT statements for the rdl-sis tables the migration reads,
with every personal value replaced deterministically (HMAC-SHA256 with the salt): names (Turkish /
Azerbaijani letters kept), e-mails (`@example.invalid`), phones, birth dates (year kept), password
hashes (bcrypt-shaped placeholders), ORCID (checksum-valid), Scopus/ResearcherID/Scholar/YÖKSİS ids
(pseudonymised by value, so equal ids stay equal), free-text CV/duty fields, author names inside form
entries and staged rows (a colleague's real name becomes that colleague's pseudonym), staged
`raw_data`, harvest snapshots (only `requested_at` and `overview` kept). Ids, row counts, units,
titles of works, dates and metrics are kept. Tokens, tickets, messages, e-mail campaigns, settings,
Newton scores and PDFs are not extracted.

To use it as Ultra dev data: create an empty database, apply rdl-sis' own Flyway scripts
(`rdl-sis/backend/src/main/resources/db/migration`, e.g. `flyway -locations=filesystem:… migrate`),
load the file with `psql -f rdlsis-anon.sql`, then run `migrate` with that database as the source.
The same salt reproduces the same dataset.

### `plan`

```bash
RDLSIS_JDBC_URL=… ULTRA_JDBC_URL=… java -jar target/migrate-rdlsis-*.jar plan
```

Runs the complete migration inside **one target transaction and rolls it back** — the same code and
the same database constraints as `migrate`, nothing persists. Output in `out/plan/`:
`report.md` (metrics, mapping coverage of all 93 rdl-sis categories, issue summary, per-phase write
counts), `metrics.csv`, `coverage.csv`, `issues.csv` (every unmappable / incomplete / dropped value
with the rdl-sis entity id and the raw value — **contains personal data**).

### `migrate`

```bash
RDLSIS_JDBC_URL=… ULTRA_JDBC_URL=… java -jar target/migrate-rdlsis-*.jar migrate --migration-date 2027-02-01
```

Order: units → people (persons, accounts, affiliations, appointments + derived roles, identifiers,
degrees, metric history) → publications → other CV records → rejection memory → MAW first-sync
baseline → legacy URL redirects → difference report (`out/migrate/`).

- **Idempotent:** each written entity is recorded in `migrate_rdlsis.migration_map` with a checksum of
  its migrated payload. A re-run skips unchanged entities, updates changed ones and never overwrites a
  row that was edited in Ultra after migration (`version > 0` → `CONFLICT EDITED_IN_ULTRA`).
- **Resumable:** commits every 500 writes and at the end of each phase; after an interruption just
  run `migrate` again.
- Exit code 2 when the target is not ready (preflight).

### `report`

Recomputes the difference report from the current target state (`out/report/`), using the issues of
the latest run of each phase.

## Tests

```bash
mvn -B -q test
```

Needs Docker (Testcontainers: `postgres:15-alpine` for rdl-sis, `postgres:17-alpine` for Ultra). The
source schema is built from rdl-sis' migration files on disk (`../../../rdl-sis/...`, read only), the
target from Ultra's (`../../apps/api/src/main/resources/db/migration`, filesystem location — `apps/api`
is not built); the catalogue install is simulated by the test helper `CatalogInstall`. Override paths
with `-Drdlsis.migrations=… -Dultra.migrations=… -Dultra.catalog=…`. The fixture report of the main
test is kept in `target/fixture-report/`.

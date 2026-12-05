package ops

import (
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"rdlultra.net/agent/internal/jobs"
)

// Restore drill (backup.verify with drill: true; infra/backup/drill.sh in the agent): the logical dump is restored
// into a throw-away PostgreSQL inside a one-off container (no network, its own anonymous data volume removed with
// the container), checked, and timed. Production is not touched. Targets (PLAN F8, kurulum-yonetimi §11 O4):
// RTO ≤ 2 h (the logical restore), RPO ≤ 15 min (age of the newest archived WAL segment at drill time).

const (
	drillRTOTarget = 2 * time.Hour
	drillRPOTarget = 15 * time.Minute
)

// DrillReport is the result of a restore drill.
type DrillReport struct {
	Passed                bool             `json:"passed"`
	RTOSeconds            int              `json:"rtoSeconds"`
	RTOOk                 bool             `json:"rtoOk"`
	RPOSeconds            *int64           `json:"rpoSeconds"`
	RPOOk                 *bool            `json:"rpoOk"`
	SchemaVersion         string           `json:"schemaVersion"`
	ExpectedSchemaVersion string           `json:"expectedSchemaVersion"`
	SchemaOk              bool             `json:"schemaOk"`
	Counts                map[string]int64 `json:"counts"`
	LastWrite             string           `json:"lastWrite"`
	At                    time.Time        `json:"at"`
	Problems              []string         `json:"problems"`
}

// drillCounts: label → SQL (each guarded: a missing table yields -1 instead of failing the drill).
var drillCounts = [][2]string{
	{"institutions", "select count(*) from institution_settings"},
	{"people", "select count(*) from person where deleted_at is null"},
	{"publications", "select count(*) from publication where deleted_at is null"},
	{"records", "select count(*) from cv_record where deleted_at is null"},
	{"auditEvents", "select count(*) from audit_event"},
}

func (s *Service) runDrill(ctx context.Context, jc *jobs.JobContext, id string, rep *VerifyReport) (*DrillReport, error) {
	dr := &DrillReport{Counts: map[string]int64{}, Problems: []string{}}
	dir := filepath.Join(s.Cfg.BackupsDir(), "base", id)
	if b, err := os.ReadFile(filepath.Join(dir, "schema-version.txt")); err == nil {
		dr.ExpectedSchemaVersion, _, _ = strings.Cut(strings.TrimSpace(string(b)), "|")
	}
	dec, _ := decryptCmd(rep.Encryption, idPathFor(rep.Encryption))
	var counts strings.Builder
	for _, c := range drillCounts {
		fmt.Fprintf(&counts, "echo \"count.%s=$(q \"%s\" 2>/dev/null || echo -1)\"\n", c[0], c[1])
	}
	script := `set -eu
START=$(date +%s)
export PGDATA=` + pgDataPath + `/drill
initdb -D "$PGDATA" -U rdlultra --auth=trust -E UTF8 >/dev/null
pg_ctl -D "$PGDATA" -o "-c listen_addresses='' -k /tmp -c fsync=off -c full_page_writes=off" -w -l /tmp/drill-pg.log start >/dev/null
trap 'pg_ctl -D "$PGDATA" -m immediate stop >/dev/null 2>&1 || true' EXIT
export PGHOST=/tmp PGUSER=rdlultra
createdb rdlultra
q() { psql -d rdlultra -XAtc "$1"; }
q "create extension if not exists ltree; create extension if not exists pg_trgm" >/dev/null
dec() { ` + dec + `; }
set -o pipefail
dec "/backup/base/$BACKUP_ID/` + rep.DumpFile + `" | pg_restore -d rdlultra --no-owner --exit-on-error
set +o pipefail
echo "schema=$(q 'select version from flyway_schema_history where success order by installed_rank desc limit 1' 2>/dev/null || true)"
` + counts.String() + `echo "lastwrite=$(q "select coalesce(to_char(max(occurred_at) at time zone 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"'), '') from audit_event" 2>/dev/null || true)"
echo "rto=$(( $(date +%s) - START ))"`
	spec := s.toolSpec(pgUser, "", script,
		mountOf(s.Cfg.BackupsMount, "/backup", true),
		mountOf(s.Cfg.RestoreSecretsMount, "/run/secrets/ultra", true))
	spec.Env = []string{"BACKUP_ID=" + id}
	spec.MemoryBytes = 2 << 30
	var out []string
	start := s.Now()
	runErr := s.runTool(ctx, jc, "drill", spec, &out, nil)
	if errors.Is(runErr, jobs.ErrCancelled) {
		return nil, runErr
	}
	kv := keyValues(out)
	dr.At = s.Now().UTC().Truncate(time.Second)
	dr.RTOSeconds = int(s.Now().Sub(start).Seconds())
	if v, err := strconv.Atoi(kv["rto"]); err == nil && v > 0 {
		dr.RTOSeconds = v
	}
	dr.RTOOk = time.Duration(dr.RTOSeconds)*time.Second <= drillRTOTarget
	dr.SchemaVersion = kv["schema"]
	dr.LastWrite = kv["lastwrite"]
	for _, c := range drillCounts {
		if v, err := strconv.ParseInt(kv["count."+c[0]], 10, 64); err == nil {
			dr.Counts[c[0]] = v
		}
	}
	if wal := walInfo(filepath.Join(s.Cfg.BackupsDir(), "wal"), s.Now()); wal != nil {
		if a, ok := wal["ageSeconds"].(int64); ok {
			ok := time.Duration(a)*time.Second <= drillRPOTarget
			dr.RPOSeconds, dr.RPOOk = &a, &ok
		}
	}
	dr.SchemaOk = dr.SchemaVersion != "" && (dr.ExpectedSchemaVersion == "" || dr.ExpectedSchemaVersion == "unknown" || dr.SchemaVersion == dr.ExpectedSchemaVersion)
	if runErr != nil {
		dr.Problems = append(dr.Problems, "logical restore failed: "+runErr.Error())
	}
	if !dr.SchemaOk {
		dr.Problems = append(dr.Problems, fmt.Sprintf("schema version %q, expected %q", dr.SchemaVersion, dr.ExpectedSchemaVersion))
	}
	if !dr.RTOOk {
		dr.Problems = append(dr.Problems, fmt.Sprintf("RTO %ds exceeds the 2 h target", dr.RTOSeconds))
	}
	if dr.RPOOk != nil && !*dr.RPOOk {
		dr.Problems = append(dr.Problems, fmt.Sprintf("newest archived WAL is %ds old (RPO target 15 min)", *dr.RPOSeconds))
	}
	dr.Passed = len(dr.Problems) == 0
	jc.Logf(map[bool]string{true: "info", false: "error"}[dr.Passed], "drill %s: RTO %ds (target ≤ 7200 s), schema %s (expected %s), counts %v",
		map[bool]string{true: "passed", false: "failed"}[dr.Passed], dr.RTOSeconds, orDash(dr.SchemaVersion), orDash(dr.ExpectedSchemaVersion), dr.Counts)
	if !dr.Passed {
		return dr, &jobs.CodedError{Code: "drill_failed", Err: errors.New(strings.Join(dr.Problems, "; "))}
	}
	return dr, nil
}

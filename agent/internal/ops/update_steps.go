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

	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/fsutil"
	"rdlultra.net/agent/internal/jobs"
)

// ---- migration rehearsal

// rehearse restores the pre-update backup into a throw-away PostgreSQL (current backup image: same major as the
// live database), starts the new API image against it with scheduling disabled (no mails, no harvests, no jobs) and
// waits until it is ready: Flyway has applied the new release's migrations to a copy of the real data. Everything
// runs on the internal rehearsal network (no route to the live database) and is removed afterwards. Returns the
// Flyway version the rehearsal reached.
func (s *Service) rehearse(ctx context.Context, jc *jobs.JobContext, st *updateState, backupID string, rep *VerifyReport) (string, error) {
	ok, err := s.D.NetworkExists(ctx, s.Cfg.RehearsalNetwork)
	if err != nil {
		return "", err
	}
	if !ok {
		jc.Logf("warn", "network %s does not exist (installation older than the rehearsal network): migration rehearsal skipped; the pre-update backup and the automatic rollback still apply", s.Cfg.RehearsalNetwork)
		st.Warnings = append(st.Warnings, "rehearsal_skipped")
		return "", nil
	}
	bg := context.WithoutCancel(ctx)
	defer func() {
		for _, n := range []string{"rapi", "rvk", "rdb"} {
			name := "rdlultra-job-" + jc.ID() + "-" + n
			_ = s.D.Kill(bg, name)
			_ = s.D.Remove(bg, name)
		}
	}()
	api, err := s.ServiceContainer(ctx, "api")
	if err != nil {
		return "", fmt.Errorf("api: %w", err)
	}
	apiIn, err := s.D.Inspect(ctx, api.ID)
	if err != nil {
		return "", err
	}
	prefix := "rdlultra-job-" + jc.ID() + "-"
	start := s.Now()
	dec, _ := decryptCmd(rep.Encryption, idPathFor(rep.Encryption))
	dbScript := `set -eu
export PGDATA=` + pgDataPath + `/rehearsal
initdb -D "$PGDATA" -U rdlultra --auth=trust -E UTF8 >/dev/null
echo "host all all all trust" >> "$PGDATA/pg_hba.conf"
pg_ctl -D "$PGDATA" -o "-c listen_addresses='' -k /tmp -c fsync=off" -w -l /tmp/pg.log start >/dev/null
export PGHOST=/tmp PGUSER=rdlultra
createdb rdlultra
psql -d rdlultra -XAtc "create extension if not exists ltree; create extension if not exists pg_trgm" >/dev/null
dec() { ` + dec + `; }
set -o pipefail
dec "/backup/base/$BACKUP_ID/$DUMP" | pg_restore -d rdlultra --no-owner --exit-on-error
set +o pipefail
echo "restored schema $(psql -d rdlultra -XAtc 'select version from flyway_schema_history where success order by installed_rank desc limit 1' 2>/dev/null || true)"
pg_ctl -D "$PGDATA" -w stop >/dev/null
touch /tmp/ready
exec postgres -D "$PGDATA" -c listen_addresses='*' -k /tmp -c fsync=off -c full_page_writes=off`
	db := s.toolSpec(pgUser, s.Cfg.RehearsalNetwork, dbScript,
		mountOf(s.Cfg.BackupsMount, "/backup", true),
		mountOf(s.Cfg.RestoreSecretsMount, "/run/secrets/ultra", true))
	db.Env = []string{"BACKUP_ID=" + backupID, "DUMP=" + rep.DumpFile}
	db.MemoryBytes = 2 << 30
	db.Healthcheck = &docker.Healthcheck{Test: []string{"CMD-SHELL", "test -f /tmp/ready && pg_isready -h /tmp -U rdlultra -d rdlultra"},
		Interval: 5 * time.Second, Timeout: 5 * time.Second, Retries: 3, StartPeriod: 2 * time.Hour}
	dbID, err := s.startDetached(ctx, jc, "rdb", db)
	if err != nil {
		return "", err
	}
	vk := docker.CreateSpec{
		Image: st.FromEnv["VALKEY_IMAGE"], Entrypoint: []string{"valkey-server"},
		Cmd:  []string{"/run/secrets/ultra/valkey.conf", "--save", "", "--appendonly", "no"},
		User: "999:1000", NetworkMode: s.Cfg.RehearsalNetwork, MemoryBytes: 256 << 20,
		Mounts: []docker.Mount{{Type: "bind", Source: filepath.ToSlash(filepath.Join(s.Cfg.SecretsDir(), "runtime", "valkey")), Target: "/run/secrets/ultra", ReadOnly: true}},
	}
	if _, err := s.startDetached(ctx, jc, "rvk", vk); err != nil {
		return "", err
	}
	jc.Logf("info", "restoring backup %s into the rehearsal database", backupID)
	if _, err := s.waitHealthyFor(ctx, jc, dbID, s.Cfg.RestoreTimeout); err != nil {
		s.tailContainer(bg, jc, dbID, "rehearsal db", 20)
		return "", fmt.Errorf("rehearsal database: %w", err)
	}
	env := rehearsalEnv(apiIn.Config.Env, prefix+"rdb", prefix+"rvk")
	apiSpec := docker.CreateSpec{
		Image: st.ToEnv["API_IMAGE"], Env: env, NetworkMode: s.Cfg.RehearsalNetwork, MemoryBytes: 2 << 30,
		Mounts: []docker.Mount{{Type: "bind", Source: filepath.ToSlash(filepath.Join(s.Cfg.SecretsDir(), "runtime", "api")), Target: "/run/secrets/ultra", ReadOnly: true}},
	}
	apiID, err := s.startDetached(ctx, jc, "rapi", apiSpec)
	if err != nil {
		return "", err
	}
	jc.Logf("info", "new API %s started against the copy (scheduling disabled); waiting for readiness", st.To)
	if _, err := s.waitHealthyFor(ctx, jc, apiID, 15*time.Minute); err != nil {
		s.tailContainer(bg, jc, apiID, "rehearsal api", 40)
		return "", fmt.Errorf("the new API did not become ready on a copy of the data (migrations?): %w", err)
	}
	script := `set -eu; echo "schema=$(psql -h "$DB" -U rdlultra -d rdlultra -XAtc "select version from flyway_schema_history where success order by installed_rank desc limit 1")"`
	q := s.toolSpec(rootUser, s.Cfg.RehearsalNetwork, script)
	q.Env = []string{"DB=" + prefix + "rdb"}
	var out []string
	if err := s.runTool(ctx, jc, "rschema", q, &out, nil); err != nil {
		return "", err
	}
	schema := keyValues(out)["schema"]
	jc.Logf("info", "rehearsal passed in %ds: migrations of %s applied to a copy of backup %s (schema %s)", int(s.Now().Sub(start).Seconds()), st.To, backupID, orDash(schema))
	return schema, nil
}

// rehearsalEnv takes the live API's compose environment (no image defaults) and points it at the throw-away services.
func rehearsalEnv(live []string, db, valkey string) []string {
	drop := map[string]bool{"PATH": true, "HOME": true, "HOSTNAME": true, "LANG": true, "LANGUAGE": true, "LC_ALL": true,
		"DB_URL": true, "REDIS_HOST": true, "REDIS_PORT": true, "APP_SCHEDULING_ENABLED": true, "APP_ERASURE_LEDGER_DIR": true}
	var out []string
	for _, kv := range live {
		k, _, _ := strings.Cut(kv, "=")
		if drop[k] || strings.HasPrefix(k, "JAVA_") || strings.HasPrefix(k, "JDK_") || strings.HasPrefix(k, "JRE_") {
			continue
		}
		out = append(out, kv)
	}
	return append(out, "DB_URL=jdbc:postgresql://"+db+":5432/rdlultra", "REDIS_HOST="+valkey, "REDIS_PORT=6379",
		"APP_SCHEDULING_ENABLED=false", "APP_ERASURE_LEDGER_DIR=/tmp/erasure-ledger")
}

// startDetached creates and starts a labelled job container without waiting for it (removed by Cleanup).
func (s *Service) startDetached(ctx context.Context, jc runner, step string, spec docker.CreateSpec) (string, error) {
	if spec.Labels == nil {
		spec.Labels = map[string]string{}
	}
	spec.Labels[LabelManaged] = "true"
	spec.Labels[LabelJob] = jc.ID()
	name := "rdlultra-job-" + jc.ID() + "-" + step
	bg := context.WithoutCancel(ctx)
	_ = s.D.Remove(bg, name)
	id, err := s.D.Create(bg, name, spec)
	if err != nil {
		return "", fmt.Errorf("create %s: %w", name, err)
	}
	if err := s.D.Start(bg, id); err != nil {
		_ = s.D.Remove(bg, id)
		return "", fmt.Errorf("start %s: %w", name, err)
	}
	return id, nil
}

func (s *Service) tailContainer(ctx context.Context, jc runner, id, what string, n int) {
	_ = s.D.Logs(ctx, id, docker.LogOptions{Tail: n}, func(l docker.LogLine) error {
		jc.Logf("warn", "%s: %s", what, l.Line)
		return nil
	})
}

// ---- agent hand-over

// handover replaces the agent itself, last. A detached helper (new backup image, compose through the proxy;
// deliberately without the job label so the next agent's recovery leaves it alone) recreates ultra-agent from the
// already rewritten ultra.env and waits for the new agent to acknowledge (agent/state/update/<job>/agent-ack). Without
// an acknowledgement in ULTRA_HANDOVER_TIMEOUT it writes the previous AGENT_IMAGE back and recreates the previous
// agent. Whichever agent then runs completes the job (Resume). Returns true when the new agent took over.
func (s *Service) handover(ctx context.Context, jc runner, jobID string, st *updateState) (bool, error) {
	if !imageRefRe.MatchString(st.AgentFrom) {
		return false, fmt.Errorf("previous agent image %q is not digest-pinned", st.AgentFrom)
	}
	dir := s.updateDir(jobID)
	ack, result := filepath.Join(dir, "agent-ack"), filepath.Join(dir, "handover-result")
	_ = os.Remove(ack)
	_ = os.Remove(result)
	st.Phase = "agent-handover"
	if err := s.saveUpdateState(jobID, st); err != nil {
		return false, err
	}
	files, envFile, err := s.composeFiles(ctx)
	if err != nil {
		return false, err
	}
	secs := int(s.Cfg.HandoverTimeout.Seconds())
	script := `set -eu
args=""
for f in $COMPOSE_FILES; do args="$args -f $f"; done
# shellcheck disable=SC2086
up() { docker compose -p "$PROJECT" $args --env-file "$ENV_FILE" up -d --no-deps --pull never ultra-agent; }
up || echo "recreating the agent failed" >&2
i=0
while [ $i -lt "$TIMEOUT" ]; do
  if [ -s /handover/agent-ack ]; then echo ok > /handover/handover-result; exit 0; fi
  sleep 2; i=$((i + 2))
done
echo "no acknowledgement from the new agent after $TIMEOUT s: restoring the previous agent" >&2
sed -i "s|^AGENT_IMAGE=.*|AGENT_IMAGE=$PREV|" "$ENV_FILE"
up || { echo failed > /handover/handover-result; exit 1; }
echo reverted > /handover/handover-result`
	spec := s.composeSpec(st.HelperImage, files, envFile, script, nil, true)
	spec.Env = append(spec.Env, "PREV="+st.AgentFrom, "TIMEOUT="+strconv.Itoa(secs))
	spec.Mounts = append(spec.Mounts, docker.Mount{Type: "bind", Source: filepath.ToSlash(dir), Target: "/handover"})
	spec.AutoRemove = true
	spec.Labels = map[string]string{LabelManaged: "true", LabelHelper: jobID}
	name := "rdlultra-job-" + jobID + "-handover"
	bg := context.WithoutCancel(ctx)
	_ = s.D.Remove(bg, name)
	id, err := s.D.Create(bg, name, spec)
	if err != nil {
		return false, fmt.Errorf("create %s: %w", name, err)
	}
	if err := s.D.Start(bg, id); err != nil {
		_ = s.D.Remove(bg, id)
		return false, fmt.Errorf("start %s: %w", name, err)
	}
	jc.Logf("info", "agent hand-over started: ultra-agent is recreated from %s (fallback to the previous agent after %d s)", st.AgentTo, secs)
	return s.awaitHandover(ctx, jc, result, s.Cfg.HandoverTimeout+2*time.Minute)
}

// awaitHandover waits for the helper's verdict; when this agent is being stopped meanwhile the job is handed over.
func (s *Service) awaitHandover(ctx context.Context, jc runner, result string, timeout time.Duration) (bool, error) {
	deadline := time.Now().Add(timeout)
	for {
		if b, err := os.ReadFile(result); err == nil {
			switch strings.TrimSpace(string(b)) {
			case "ok":
				return true, nil
			case "reverted":
				return false, errors.New("the new agent did not acknowledge in time; the previous agent was restored")
			case "failed":
				return false, errors.New("recreating the agent failed; check the agent container on the host")
			}
		}
		if s.Engine != nil && s.Engine.Closing() {
			return false, jobs.ErrHandover
		}
		if time.Now().After(deadline) {
			return false, errors.New("no verdict from the agent hand-over helper")
		}
		jc.Beat()
		select {
		case <-ctx.Done():
			return false, ctx.Err()
		case <-time.After(s.PollEvery):
		}
	}
}

// selfImage is the image id of this agent's own container ("" when not running in a container).
func (s *Service) selfImage(ctx context.Context) string {
	host, err := os.Hostname()
	if err != nil {
		return ""
	}
	in, err := s.D.Inspect(ctx, host)
	if err != nil {
		return ""
	}
	return in.Image
}

// resumeUpdate decides the outcome of an update or rollback interrupted by an agent restart (jobs.Op.Resume).
func (s *Service) resumeUpdate(ctx context.Context, j *jobs.Job, logf func(string, string)) (*jobs.Outcome, error) {
	st := s.loadUpdateState(j.ID)
	if st == nil {
		return nil, nil
	}
	r := recoveryRunner{id: j.ID, logf: logf}
	switch st.Phase {
	case "", "prepared":
		logf("info", "nothing had been changed yet")
		return nil, nil
	case "done":
		return &jobs.Outcome{State: jobs.Succeeded, Result: s.resultOf(st, true)}, nil
	case "agent-handover":
		return s.resumeHandover(ctx, r, j, st)
	case "healthy":
		// the new release passed the health gate: complete forward (the agent stays the previous one)
		if !st.MaintenanceWasOn {
			if err := s.clearMaintenance(); err != nil {
				return nil, err
			}
		}
		if st.AgentTo != st.AgentFrom {
			if err := s.writeEnvValues(map[string]string{"AGENT_IMAGE": st.AgentFrom}); err != nil {
				return nil, err
			}
			st.AgentTo = st.AgentFrom
			st.Warnings = append(st.Warnings, "agent_not_updated")
			logf("warn", "the agent restarted before its own update; it stays on the previous version (run the update again to update it)")
		}
		return &jobs.Outcome{State: jobs.Succeeded, Result: s.completed(j.ID, st, false)}, nil
	default:
		logf("warn", "the agent restarted during the "+st.Kind+" (phase "+st.Phase+"); rolling back to "+st.From)
		if err := s.revert(ctx, r, j.ID, st); err != nil {
			return nil, err
		}
		s.addHistory(UpdateRecord{JobID: j.ID, Kind: st.Kind, From: st.From, To: st.To, State: string(jobs.RolledBack), At: s.Now().UTC(), Warnings: st.Warnings})
		st.Phase = "reverted"
		_ = s.saveUpdateState(j.ID, st)
		return &jobs.Outcome{State: jobs.RolledBack, Error: &jobs.Error{Code: "rolled_back",
			Detail: fmt.Sprintf("interrupted: the agent restarted during the %s; %s restored", st.Kind, st.From)}}, nil
	}
}

func (s *Service) resultOf(st *updateState, agentUpdated bool) map[string]any {
	return map[string]any{"kind": st.Kind, "from": st.From, "to": st.To, "backup": nilIfEmpty(st.BackupID),
		"schemaBefore": nilIfEmpty(st.SchemaBefore), "schemaAfter": nilIfEmpty(st.SchemaAfter), "keptVolume": nilIfEmpty(st.KeptPG),
		"agentUpdated": agentUpdated, "warnings": st.Warnings, "hostActionRequired": st.HostActions}
}

// resumeHandover runs in the agent that starts after the hand-over helper recreated ultra-agent: the new agent
// acknowledges; the previous agent (put back by the helper) records that the agent was not updated.
func (s *Service) resumeHandover(ctx context.Context, r runner, j *jobs.Job, st *updateState) (*jobs.Outcome, error) {
	dir := s.updateDir(j.ID)
	self := s.selfImage(ctx)
	want, _, _ := s.D.ImageInspect(ctx, st.AgentTo)
	if self != "" && want != "" && self == want {
		if err := fsutil.WriteFileAtomic(filepath.Join(dir, "agent-ack"), []byte(self+"\n"), 0o600); err != nil {
			return nil, err
		}
		r.Logf("info", "new agent %s is running and acknowledged the hand-over", st.To)
		return &jobs.Outcome{State: jobs.Succeeded, Result: s.completed(j.ID, st, true)}, nil
	}
	r.Logf("warn", "this agent is not the new one (image %s); waiting for the hand-over helper", short(self))
	ok, err := s.awaitHandover(ctx, r, filepath.Join(dir, "handover-result"), s.Cfg.HandoverTimeout+2*time.Minute)
	if errors.Is(err, jobs.ErrHandover) {
		return nil, err
	}
	if !ok {
		msg := "agent_not_updated"
		if err != nil {
			r.Logf("warn", "%v", err)
		}
		st.Warnings = append(st.Warnings, msg)
		st.AgentTo = st.AgentFrom
		if cur := s.currentEnv()["AGENT_IMAGE"]; cur != st.AgentFrom {
			_ = s.writeEnvValues(map[string]string{"AGENT_IMAGE": st.AgentFrom})
		}
	}
	return &jobs.Outcome{State: jobs.Succeeded, Result: s.completed(j.ID, st, false)}, nil
}

// ---- update.rollback

func (s *Service) runRollback(ctx context.Context, jc *jobs.JobContext) (any, error) {
	var p rollbackParams
	_ = jc.Params(&p)
	st := &updateState{Kind: "rollback", From: s.Version(), StartedAt: s.Now().UTC(), Warnings: []string{}, HostActions: []string{}}
	if err := jc.Step("checks", func(ctx context.Context) error {
		offer := s.rollbackOffer()
		if !offer.Available {
			return &jobs.CodedError{Code: "rollback_unavailable", Err: fmt.Errorf("no rollback offered (%s)", offer.Reason)}
		}
		if p.ToVersion != "" && p.ToVersion != offer.ToVersion {
			return &jobs.CodedError{Code: "rollback_unavailable", Err: fmt.Errorf("the rollback offered goes to %s, not %s", offer.ToVersion, p.ToVersion)}
		}
		var rec *UpdateRecord
		for _, h := range s.history() {
			if h.JobID == offer.FromJob {
				rec = &h
			}
		}
		if rec == nil {
			return errors.New("update record not found")
		}
		var failed []string
		for _, c := range s.preChecks(ctx, jc.ID()) {
			if c.Name == "last_backup" { // a rollback must stay possible after a failed nightly backup
				continue
			}
			jc.Logf(map[bool]string{true: "info", false: "error"}[c.OK], "pre-check %s: %v %s", c.Name, c.OK, c.Detail)
			if !c.OK {
				failed = append(failed, c.Name)
			}
		}
		if len(failed) > 0 {
			return &jobs.CodedError{Code: "precheck_failed", Err: fmt.Errorf("pre-checks failed: %s", strings.Join(failed, ", "))}
		}
		cur := s.currentEnv()
		st.To, st.RollbackOf = rec.From, rec.JobID
		st.FromEnv, st.ToEnv = imageEnv(cur), rec.FromEnv
		st.ConfigAfter = rec.ConfigBefore
		st.AgentFrom, st.AgentTo = st.FromEnv["AGENT_IMAGE"], st.ToEnv["AGENT_IMAGE"]
		st.HelperImage = cur["BACKUP_IMAGE"] // the newer of the two releases (its helper has docker compose)
		if offer.Mode == "data" {
			st.DataFrom, st.DataWAL = rec.KeptPG, rec.LastWAL
			jc.Logf("warn", "the schema changed with the update: the data from before the update (%s) is put back; changes made since %s are discarded (kept in a cold copy)", rec.KeptPG, rec.At.Format(time.RFC3339))
		} else {
			jc.Logf("info", "the schema did not change with the update: only the images and configuration go back; the data stays")
		}
		st.Phase = "prepared"
		return s.saveUpdateState(jc.ID(), st)
	}); err != nil {
		return nil, err
	}
	if err := jc.Step("images", func(ctx context.Context) error {
		for k, ref := range st.ToEnv {
			if k == "ULTRA_VERSION" {
				continue
			}
			if !imageRefRe.MatchString(ref) {
				return fmt.Errorf("refusing image reference %q for %s", ref, k)
			}
			if _, _, err := s.D.ImageInspect(ctx, ref); err == nil {
				continue
			}
			if !strings.Contains(ref, "@") {
				return &jobs.CodedError{Code: "image_missing", Err: fmt.Errorf("image %s of %s is no longer present (offline installation: load its bundle again)", ref, st.To)}
			}
			jc.Logf("info", "pulling %s", ref)
			if err := s.D.PullImage(ctx, ref, nil); err != nil {
				return &jobs.CodedError{Code: "image_pull_failed", Err: fmt.Errorf("%s: %w", ref, err)}
			}
		}
		return nil
	}); err != nil {
		return nil, err
	}
	id, _, err := s.takeBackup(ctx, jc)
	if err != nil {
		return nil, err
	}
	st.BackupID = id
	return s.finishTransition(ctx, jc, st)
}

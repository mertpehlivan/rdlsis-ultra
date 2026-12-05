package ops

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"regexp"
	"strings"
	"time"

	"rdlultra.net/agent/internal/jobs"
)

// admin.reset_mfa (O7, kurulum-yonetimi §11): the break-glass path for an administrator who lost the second factor
// while no other administrator can reset it in the panel. Only the host CLI may start it (CLIOnly: root on the
// server, typed confirmation). It works while api/web are down: one SQL transaction as the application role
//   - clears the account's MFA secret and ends its sessions (sessions_valid_from = now()),
//   - stores a one-time MFA enrolment token (24 h) — only its SHA-256: the CLI generated the token locally and shows
//     it to the operator, the agent never sees it,
//   - writes the audit entry ops.break_glass.mfa_reset (actor: the CLI user, no user id) and
//   - an ops_break_glass row, from which the API notifies every other operator (OPS_BREAK_GLASS) once it runs.
// The administrator then logs in with the password and enrols a new authenticator with the token.

var (
	resetEmailRe = regexp.MustCompile(`^[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9-]{1,63}(\.[A-Za-z0-9-]{1,63})+$`)
	hexSHA256Re  = regexp.MustCompile(`^[0-9a-f]{64}$`)
)

type resetMFAParams struct {
	Email       string `json:"email"`
	TokenSHA256 string `json:"tokenSha256"`
}

func validateResetMFA(raw json.RawMessage) (json.RawMessage, error) {
	var p resetMFAParams
	if err := decodeParams(raw, &p); err != nil {
		return nil, err
	}
	p.Email = strings.TrimSpace(p.Email)
	if len(p.Email) > 254 || !resetEmailRe.MatchString(p.Email) {
		return nil, errors.New("email must be a plain e-mail address")
	}
	if !hexSHA256Re.MatchString(p.TokenSHA256) {
		return nil, errors.New("tokenSha256 must be 64 lower-case hex characters")
	}
	return json.Marshal(p)
}

// sqlString quotes a value as a SQL string literal (values are validated before; quotes are doubled regardless).
func sqlString(v string) string { return "'" + strings.ReplaceAll(v, "'", "''") + "'" }

// cleanFree keeps free text (reason, actor) printable and dollar-free for use inside a dollar-quoted block.
func cleanFree(v string, n int) string {
	v = strings.Map(func(r rune) rune {
		if r < 0x20 || r == 0x7f || r == '$' || r == '\\' {
			return ' '
		}
		return r
	}, v)
	if len(v) > n {
		v = v[:n]
	}
	return strings.TrimSpace(v)
}

func (s *Service) runResetMFA(ctx context.Context, jc *jobs.JobContext) (any, error) {
	var p resetMFAParams
	if err := jc.Params(&p); err != nil {
		return nil, err
	}
	actor, reason := "cli", ""
	if j, ok := s.Engine.Store.Get(jc.ID()); ok {
		actor, reason = cleanFree(j.RequestedBy, 200), cleanFree(j.Reason, 900)
	}
	if err := jc.Step("database", func(ctx context.Context) error { return s.ensurePostgres(ctx, jc) }); err != nil {
		return nil, err
	}
	var userID string
	if err := jc.Step("lookup", func(ctx context.Context) error {
		lines, err := s.psqlQuery(ctx, jc, "lookup", "select id || '|' || status || '|' || mfa_enabled from user_account where lower(email) = lower("+
			sqlString(p.Email)+") and deleted_at is null;")
		if err != nil {
			return err
		}
		if len(lines) == 0 || strings.TrimSpace(lines[0]) == "" {
			return &jobs.CodedError{Code: "not_found", Err: errors.New("no active account with this e-mail address")}
		}
		f := strings.Split(strings.TrimSpace(lines[0]), "|")
		if len(f) != 3 {
			return fmt.Errorf("unexpected lookup answer")
		}
		if f[1] == "DISABLED" {
			return &jobs.CodedError{Code: "conflict", Err: errors.New("the account is disabled")}
		}
		userID = f[0]
		jc.Logf("info", "account %s found (status %s, MFA enabled: %s)", userID, f[1], f[2])
		return nil
	}); err != nil {
		return nil, err
	}
	sql := fmt.Sprintf(`BEGIN;
DO $ultra$
DECLARE u record;
BEGIN
  SELECT id, person_id INTO u FROM user_account WHERE id = %[1]s::uuid AND deleted_at IS NULL FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'ultra: account vanished'; END IF;
  UPDATE user_account SET mfa_enabled = false, mfa_secret_sealed = NULL, mfa_last_step = NULL,
         sessions_valid_from = now(), updated_at = now(), version = version + 1 WHERE id = u.id;
  UPDATE user_token SET used_at = now() WHERE user_id = u.id AND purpose = 'MFA_ENROLMENT' AND used_at IS NULL;
  INSERT INTO user_token (id, user_id, purpose, token_hash, expires_at, created_at)
       VALUES (gen_random_uuid(), u.id, 'MFA_ENROLMENT', %[2]s, now() + interval '24 hours', now());
  INSERT INTO audit_event (id, occurred_at, action, entity_type, entity_id, subject_person_id, changes, reason)
       VALUES (gen_random_uuid(), now(), 'ops.break_glass.mfa_reset', 'UserAccount', u.id::text, u.person_id,
               jsonb_build_object('source', 'cli', 'actor', %[3]s, 'jobId', %[4]s, 'enrolmentTokenHours', 24), %[5]s);
  INSERT INTO ops_break_glass (id, occurred_at, kind, target_user_id, actor, job_id, reason)
       VALUES (gen_random_uuid(), now(), 'MFA_RESET', u.id, %[3]s, %[4]s, %[5]s);
END
$ultra$;
COMMIT;
`, sqlString(userID), sqlString(p.TokenSHA256), sqlString(actor), sqlString(jc.ID()), nullable(reason))
	if err := jc.Critical("reset", func(ctx context.Context) error {
		pw, err := readTrim(s.secretPath(fileDBPassword))
		if err != nil {
			return err
		}
		code, err := s.psql(ctx, jc, "reset", pw, sql)
		if err != nil {
			return err
		}
		if code != 0 {
			return fmt.Errorf("the reset transaction failed (psql exit %d); nothing was changed", code)
		}
		return nil
	}); err != nil {
		return nil, err
	}
	expires := s.Now().Add(24 * time.Hour).UTC().Truncate(time.Second)
	jc.Logf("info", "MFA of account %s reset; sessions ended; enrolment token valid until %s; other operators are notified by the API", userID, expires.Format(time.RFC3339))
	return map[string]any{"userId": userID, "enrolmentTokenExpiresAt": expires, "auditAction": "ops.break_glass.mfa_reset"}, nil
}

func nullable(v string) string {
	if v == "" {
		return "NULL"
	}
	return sqlString(v)
}

// ensurePostgres starts the postgres container when it exists but is stopped (break-glass with the stack down) and
// waits until it accepts connections.
func (s *Service) ensurePostgres(ctx context.Context, jc runner) error {
	c, err := s.ServiceContainer(ctx, "postgres")
	if err != nil {
		return err
	}
	if c.State != "running" {
		jc.Logf("info", "postgres is %s: starting it", c.State)
		if err := s.D.Start(ctx, c.ID); err != nil {
			return fmt.Errorf("start postgres: %w", err)
		}
	}
	deadline := s.Now().Add(s.HealthTimeout)
	for {
		if _, err := s.psqlQuery(ctx, jc, "ready", "select 1;"); err == nil {
			return nil
		}
		if s.Now().After(deadline) {
			return errors.New("postgres does not accept connections")
		}
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(s.PollEvery):
		}
	}
}

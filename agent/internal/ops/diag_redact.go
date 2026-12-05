package ops

import (
	"context"
	"io/fs"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"unicode"
	"unicode/utf8"

	"rdlultra.net/agent/internal/redact"
	"rdlultra.net/agent/internal/version"
)

// Strict redaction of the diagnostics bundle (O7). On top of the pattern rules of package redact (keys, tokens,
// URLs with credentials, e-mail addresses, national ids, long base64), every value found in the secrets directory
// is replaced literally, and every word of a person's or user's name in the database is replaced by [NAME]. The
// literal and name lists live only in memory while the bundle is built.

type diagRedactor struct {
	lits  []string
	names map[string]bool
}

// secretLiterals reads every regular file under secrets/ (64 KiB cap each): the trimmed content, each line and each
// KEY=value value / whitespace field of 8+ bytes.
func (s *Service) secretLiterals() []string {
	seen := map[string]bool{}
	var out []string
	add := func(v string) {
		v = strings.TrimSpace(v)
		if len(v) >= 8 && !seen[v] {
			seen[v] = true
			out = append(out, v)
		}
	}
	_ = filepath.WalkDir(s.Cfg.SecretsDir(), func(p string, d fs.DirEntry, err error) error {
		if err != nil || !d.Type().IsRegular() {
			return nil
		}
		if st, err := d.Info(); err != nil || st.Size() > 64<<10 {
			return nil
		}
		b, err := os.ReadFile(p)
		if err != nil {
			return nil
		}
		text := string(b)
		add(text)
		for _, l := range strings.Split(text, "\n") {
			add(l)
			if _, v, ok := strings.Cut(l, "="); ok {
				add(v)
			}
			for _, f := range strings.Fields(l) {
				add(strings.Trim(f, `",{}[]:`))
			}
		}
		return nil
	})
	return out
}

// nameSQL lists every name of a person or user account (one per line); read through psql into memory only.
const nameSQL = `select given_name || ' ' || family_name || ' ' || coalesce(array_to_string(name_variants, ' '), '') from person
union all select display_name from user_account;`

// personNames loads the name words (3+ letters) from the database; nil when the database is not reachable.
func (s *Service) personNames(ctx context.Context, jc runner) map[string]bool {
	lines, err := s.psqlQuery(ctx, jc, "names", nameSQL)
	if err != nil {
		return nil
	}
	names := map[string]bool{}
	for _, l := range lines {
		for _, w := range strings.FieldsFunc(l, func(r rune) bool { return !unicode.IsLetter(r) }) {
			if utf8.RuneCountInString(w) >= 3 {
				names[foldName(w)] = true
			}
		}
	}
	return names
}

func foldName(w string) string { return strings.ToLower(strings.Map(unicode.TurkishCase.ToLower, w)) }

// Text redacts one text: literals first, then the pattern rules, then name words. A 3-letter name word is replaced
// only when capitalised in the text (so "can" stays readable), longer ones in any case.
func (r *diagRedactor) Text(s string) string {
	s = redact.Text(redact.Literals(s, r.lits))
	if len(r.names) == 0 {
		return s
	}
	var b strings.Builder
	b.Grow(len(s))
	i := 0
	for i < len(s) {
		c, size := utf8.DecodeRuneInString(s[i:])
		if !unicode.IsLetter(c) {
			b.WriteString(s[i : i+size])
			i += size
			continue
		}
		j := i
		n := 0
		for j < len(s) {
			c2, sz := utf8.DecodeRuneInString(s[j:])
			if !unicode.IsLetter(c2) {
				break
			}
			j += sz
			n++
		}
		w := s[i:j]
		if n >= 3 && r.names[foldName(w)] && (n >= 4 || unicode.IsUpper(c)) {
			b.WriteString("[NAME]")
		} else {
			b.WriteString(w)
		}
		i = j
	}
	return b.String()
}

// psqlQuery runs a read-only query as the application role and returns the unaligned, tuples-only output lines
// (captured into memory, never logged).
func (s *Service) psqlQuery(ctx context.Context, jc runner, step, sql string) ([]string, error) {
	pw, err := readTrim(s.secretPath(fileDBPassword))
	if err != nil {
		return nil, err
	}
	script := `set -eu
IFS= read -r PGPASSWORD
export PGPASSWORD
exec psql -X -q -A -t -v ON_ERROR_STOP=1 -h postgres -U "$1" -d "$1" -f -`
	spec := s.toolSpec("70:70", s.Cfg.StackNetwork, script)
	spec.Cmd = []string{dbRole}
	spec.MemoryBytes = 256 << 20
	var out []string
	if err := s.runTool(ctx, jc, step, spec, &out, []byte(pw+"\n"+sql)); err != nil {
		return nil, err
	}
	return out, nil
}

// auditSummarySQL: counts per action of the last 30 days — no actors, subjects, payloads or addresses.
const auditSummarySQL = `select action || '|' || count(*) from audit_event where occurred_at > now() - interval '30 days'
group by action order by count(*) desc limit 200;`

const schemaSQL = `select coalesce(max(version), '') || '|' || count(*) from flyway_schema_history where success;`

// addDiagExtras: versions, container states (no environment), the latest hardening result, an audit summary.
func (s *Service) addDiagExtras(ctx context.Context, jc runner, z *zipWriter, add func(error)) {
	versions := map[string]any{"agent": version.Version, "release": s.Version(), "channel": s.Channel(), "images": imageEnv(s.currentEnv())}
	if info, err := s.D.Info(ctx); err == nil {
		versions["docker"] = info.ServerVersion
		versions["os"] = info.OperatingSystem
		versions["kernel"] = info.KernelVersion
	}
	if lines, err := s.psqlQuery(ctx, jc, "schema", schemaSQL); err == nil && len(lines) > 0 {
		v, n, _ := strings.Cut(lines[0], "|")
		versions["schema"] = map[string]string{"version": v, "migrations": n}
	}
	add(z.addJSON("versions.json", versions))

	type ctr struct {
		Service      string   `json:"service"`
		Name         string   `json:"name"`
		Image        string   `json:"image"`
		State        string   `json:"state"`
		Health       string   `json:"health"`
		ExitCode     int      `json:"exitCode"`
		RestartCount int      `json:"restartCount"`
		StartedAt    string   `json:"startedAt"`
		FinishedAt   string   `json:"finishedAt"`
		User         string   `json:"user"`
		ReadOnly     bool     `json:"readOnlyRootfs"`
		CapAdd       []string `json:"capAdd"`
		Ports        []string `json:"publishedPorts"`
	}
	var out []ctr
	if cs, err := s.D.ListContainers(ctx, true, LabelProject+"="+s.Cfg.Project); err == nil {
		for _, c := range cs {
			in, err := s.D.Inspect(ctx, c.ID)
			if err != nil {
				continue
			}
			r := ctr{Service: in.Config.Labels[LabelService], Name: strings.TrimPrefix(in.Name, "/"), Image: in.Config.Image,
				State: in.State.Status, Health: in.Health(), ExitCode: in.State.ExitCode, RestartCount: in.RestartCount,
				StartedAt: in.State.StartedAt, FinishedAt: in.State.FinishedAt, User: in.Config.User,
				ReadOnly: in.HostConfig.ReadonlyRootfs, CapAdd: in.HostConfig.CapAdd, Ports: []string{}}
			for p, bs := range in.NetworkSettings.Ports {
				for _, b := range bs {
					if b.HostPort != "" {
						r.Ports = append(r.Ports, hostPortDesc(b)+"->"+p)
					}
				}
			}
			out = append(out, r)
		}
	}
	sort.Slice(out, func(a, b int) bool { return out[a].Service < out[b].Service })
	add(z.addJSON("containers.json", out))

	if h := s.LatestHardening(); h != nil {
		add(z.addJSON("hardening.json", h))
	}
	if lines, err := s.psqlQuery(ctx, jc, "audit", auditSummarySQL); err == nil {
		counts := map[string]string{}
		for _, l := range lines {
			if a, n, ok := strings.Cut(l, "|"); ok {
				counts[a] = n
			}
		}
		add(z.addJSON("audit-summary.json", map[string]any{"windowDays": 30, "countsByAction": counts}))
	}
}

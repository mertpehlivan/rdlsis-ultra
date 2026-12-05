package heartbeat

import (
	"crypto/ed25519"
	"encoding/base64"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func ip(v int) *int { return &v }

// Sample is a complete valid payload.
func Sample() *Payload {
	return &Payload{Schema: SchemaID, InstallationID: "5b0f7c1e-1111-4222-8333-944455556666", SentAt: "2026-12-05T03:00:00Z",
		Release:    Release{Version: "0.2.0", AgentVersion: "0.2.0", Channel: "stable"},
		Components: Components{API: Healthy, Web: Healthy, Postgres: Healthy, Valkey: Healthy, S3: Running, Caddy: Running, Agent: Healthy},
		TLS:        TLS{Mode: "acme", CertDaysLeft: ip(61)},
		Backup:     Backup{LastSuccessAgeHours: ip(12), LastDrillAgeDays: ip(30), OffsiteConfigured: true},
		Disk:       Disk{UsedPercent: ip(41)}, Settings: Settings{Version: 3},
		Hardening: &Hardening{Pass: 23, Warn: 2, Fail: 1}, Import: Import{SessionOpen: false}}
}

// fixedFormats are the only patterns a string may use besides an enumeration: installation id, timestamp, version.
var fixedFormats = map[string]string{
	"installationId": `^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$`,
	"sentAt":         `^20[0-9]{2}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])T([01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9]Z$`,
	"version":        `^(unknown|dev|(0|[1-9][0-9]{0,3})\.(0|[1-9][0-9]{0,3})\.(0|[1-9][0-9]{0,3})(-(alpha|beta|rc)\.(0|[1-9][0-9]{0,2}))?)$`,
}

// TestSchemaHasNoFreeText is the K28 acceptance at schema level: every object is closed, every string is an
// enumeration or one of three fixed formats, every number is bounded, there are no arrays.
func TestSchemaHasNoFreeText(t *testing.T) {
	s, err := Schema()
	if err != nil {
		t.Fatal(err)
	}
	strings_ := 0
	var walk func(n *Node, path string)
	walk = func(n *Node, path string) {
		if n.HasType("object") {
			if !n.Closed {
				t.Errorf("%s: additionalProperties is not false", path)
			}
			if len(n.Required) != len(n.Properties) {
				t.Errorf("%s: every property must be required (fixed shape)", path)
			}
		}
		if n.HasType("string") {
			strings_++
			switch {
			case len(n.Enum) > 0 && n.Pattern == nil:
			case len(n.Enum) == 0 && n.Pattern != nil:
				ok := false
				for _, f := range fixedFormats {
					if n.PatternSrc == f {
						ok = true
					}
				}
				if !ok {
					t.Errorf("%s: pattern %q is not one of the fixed formats", path, n.PatternSrc)
				}
			default:
				t.Errorf("%s: a string must be an enumeration or a fixed format", path)
			}
		}
		if (n.HasType("integer") || n.HasType("number")) && (n.Minimum == nil || n.Maximum == nil) {
			t.Errorf("%s: numbers must be bounded", path)
		}
		if n.HasType("number") {
			t.Errorf("%s: only integers (no floating point formatting differences)", path)
		}
		for k, c := range n.Properties {
			walk(c, path+"."+k)
		}
	}
	walk(s, "$")
	if strings_ < 10 {
		t.Fatalf("walk did not reach the string fields (%d)", strings_)
	}
	if b, _ := os.ReadFile(filepath.Join("schema", "heartbeat.v1.json")); string(b) != string(schemaJSON) {
		t.Fatal("embedded schema differs from the shared file")
	}
}

func TestSampleIsValidAndCanonical(t *testing.T) {
	b, v, err := Build(Sample())
	if err != nil {
		t.Fatalf("%v %v", err, v)
	}
	p, v := Validate(b)
	if len(v) > 0 || p.Hardening.Fail != 1 {
		t.Fatalf("%v", v)
	}
	// nulls and the absent hardening audit are valid too
	q := Sample()
	q.TLS.CertDaysLeft, q.Backup.LastSuccessAgeHours, q.Backup.LastDrillAgeDays, q.Disk.UsedPercent, q.Hardening = nil, nil, nil, nil, nil
	q.TLS.Mode, q.Release.Version = "internal", "unknown"
	if _, v, err := Build(q); err != nil {
		t.Fatalf("%v", v)
	}
}

func mutate(t *testing.T, f func(m map[string]any)) []byte {
	t.Helper()
	b, _ := Encode(Sample())
	var m map[string]any
	json.Unmarshal(b, &m)
	f(m)
	out, _ := json.Marshal(m)
	return out
}

func TestValidateRejects(t *testing.T) {
	good, _ := Encode(Sample())
	cases := map[string][]byte{
		"extra top-level field": mutate(t, func(m map[string]any) { m["domain"] = "arastirma.example.edu.tr" }),
		"extra nested field":    mutate(t, func(m map[string]any) { m["tls"].(map[string]any)["domain"] = "x.edu.tr" }),
		"admin e-mail":          mutate(t, func(m map[string]any) { m["adminEmail"] = "ayse.kara@example.edu.tr" }),
		"free-text version":     mutate(t, func(m map[string]any) { m["release"].(map[string]any)["version"] = "0.2.0 by Ayşe Kara" }),
		"prerelease label":      mutate(t, func(m map[string]any) { m["release"].(map[string]any)["version"] = "0.2.0-ayse.1" }),
		"ip as installation":    mutate(t, func(m map[string]any) { m["installationId"] = "10.0.0.5" }),
		"unknown component":     mutate(t, func(m map[string]any) { m["components"].(map[string]any)["ayse-laptop"] = "running" }),
		"component free text":   mutate(t, func(m map[string]any) { m["components"].(map[string]any)["api"] = "down since ayse@x" }),
		"string as number":      mutate(t, func(m map[string]any) { m["disk"].(map[string]any)["usedPercent"] = "41 %" }),
		"out of range":          mutate(t, func(m map[string]any) { m["disk"].(map[string]any)["usedPercent"] = 101 }),
		"float":                 mutate(t, func(m map[string]any) { m["disk"].(map[string]any)["usedPercent"] = 41.5 }),
		"array":                 mutate(t, func(m map[string]any) { m["hardening"] = []any{"tls", "ssh"} }),
		"missing field":         mutate(t, func(m map[string]any) { delete(m, "import") }),
		"wrong schema":          mutate(t, func(m map[string]any) { m["schema"] = "rdlultra.heartbeat/v2" }),
		"bad date":              mutate(t, func(m map[string]any) { m["sentAt"] = "2026-02-31T03:00:00Z" }),
		// same keys and values as a valid payload, but not the canonical bytes: smuggling channels
		"duplicate key": []byte(strings.Replace(string(good), `"schema":"rdlultra.heartbeat/v1",`,
			`"schema":"Ayşe Kara, ayse@example.edu.tr","schema":"rdlultra.heartbeat/v1",`, 1)),
		"white space":  []byte(strings.Replace(string(good), `,"release"`, `, "release"`, 1)),
		"escaped text": []byte(strings.Replace(string(good), `"stable"`, "\"st\\u0061ble\"", 1)),
		"trailing":     append(append([]byte{}, good...), []byte(` {"name":"Ayşe"}`)...),
		"oversized":    append(append([]byte{}, good[:len(good)-1]...), []byte(`,"pad":"`+strings.Repeat("x", 9000)+`"}`)...),
	}
	for name, b := range cases {
		if _, v := Validate(b); len(v) == 0 {
			t.Errorf("%s: accepted", name)
		} else {
			for _, msg := range v {
				for _, leak := range []string{"Ayşe", "ayse", "example.edu.tr", "10.0.0.5"} {
					if strings.Contains(msg, leak) {
						t.Errorf("%s: violation message carries a value: %q", name, msg)
					}
				}
			}
		}
	}
	if _, v := Validate(good); len(v) != 0 {
		t.Fatalf("good payload rejected: %v", v)
	}
}

func TestBuildRefusesInvalid(t *testing.T) {
	p := Sample()
	p.Components.API = "Ayşe's container"
	if b, _, err := Build(p); err == nil || b != nil {
		t.Fatal("invalid payload built")
	}
	if SafeVersion("0.2.0-custom+ayse") != "unknown" || SafeVersion("1.4.2") != "1.4.2" || SafeVersion("0.3.0-rc.1") != "0.3.0-rc.1" {
		t.Fatal("SafeVersion")
	}
}

func TestSignatureRoundTrip(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "fleet_ed25519.key")
	priv, created, err := LoadOrCreateKey(path)
	if err != nil || !created {
		t.Fatal(err)
	}
	if fi, _ := os.Stat(path); fi.Mode().Perm()&0o077 != 0 && os.PathSeparator == '/' {
		t.Fatalf("key mode %v", fi.Mode())
	}
	again, created, err := LoadOrCreateKey(path)
	if err != nil || created || !again.Equal(priv) {
		t.Fatal("key not reloaded")
	}
	body, _ := Encode(Sample())
	now := time.Unix(1_796_000_000, 0)
	h := Headers(priv, Sample().InstallationID, now, body)
	get := func(k string) string { return h[k] }
	pub, id, err := VerifyRequest(get, body, now.Add(time.Minute))
	if err != nil || id != Sample().InstallationID || !pub.Equal(priv.Public()) {
		t.Fatalf("%v", err)
	}
	if _, _, err := VerifyRequest(get, append([]byte(" "), body...), now); err != ErrBadSignature {
		t.Fatalf("tampered body: %v", err)
	}
	if _, _, err := VerifyRequest(get, body, now.Add(20*time.Minute)); err != ErrClockSkew {
		t.Fatalf("skew: %v", err)
	}
	if _, _, err := VerifyRequest(func(string) string { return "" }, body, now); err != ErrUnsigned {
		t.Fatalf("unsigned: %v", err)
	}
	// another key cannot sign for the same headers
	_, other, _ := ed25519.GenerateKey(nil)
	h2 := Headers(other, Sample().InstallationID, now, body)
	h2[HeaderPublicKey] = h[HeaderPublicKey]
	if _, _, err := VerifyRequest(func(k string) string { return h2[k] }, body, now); err != ErrBadSignature {
		t.Fatalf("foreign signature: %v", err)
	}
	// a different installation id in the header invalidates the signature
	h3 := map[string]string{}
	for k, v := range h {
		h3[k] = v
	}
	h3[HeaderInstallation] = "5b0f7c1e-1111-4222-8333-000000000000"
	if _, _, err := VerifyRequest(func(k string) string { return h3[k] }, body, now); err != ErrBadSignature {
		t.Fatalf("id swap: %v", err)
	}
	if _, err := base64.StdEncoding.DecodeString(h[HeaderSignature]); err != nil {
		t.Fatal(err)
	}
	os.WriteFile(path, []byte("garbage"), 0o600)
	if _, _, err := LoadOrCreateKey(path); err == nil {
		t.Fatal("corrupt key accepted")
	}
}

func TestSchemaParserRefusesUnknownKeywords(t *testing.T) {
	for _, bad := range []string{
		`{"type":"object","patternProperties":{}}`,
		`{"type":"object","additionalProperties":true}`,
		`{"type":"string","pattern":"[a-z]+"}`,
		`{"type":"array"}`,
		`{"type":"string","format":"email"}`,
		`{"properties":{}}`,
	} {
		if _, err := ParseSchema([]byte(bad)); err == nil {
			t.Errorf("accepted %s", bad)
		}
	}
}

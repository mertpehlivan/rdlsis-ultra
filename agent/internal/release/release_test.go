package release

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"os"
	"strings"
	"testing"
)

func digest(n int) string { return fmt.Sprintf("sha256:%064x", n) }

// testManifest returns a valid manifest (as bytes) for version, with tlog as given.
func testManifest(t *testing.T, version, minFrom string, tlog bool, keySum string) []byte {
	t.Helper()
	img := func(n int, ref string) map[string]any {
		return map[string]any{"ref": ref, "digest": digest(n), "tag": ref + ":" + version,
			"platforms": map[string]any{"amd64": map[string]string{"manifestDigest": digest(n + 100), "configDigest": digest(n + 200)}}}
	}
	signing := map[string]any{"cosignVersion": "v3.1.4", "transparencyLog": tlog}
	if keySum != "" {
		signing["publicKeySha256"] = keySum
	}
	m := map[string]any{
		"schema": Schema, "version": version, "channel": "stable", "minFromVersion": minFrom, "releasedAt": "2026-12-01T10:00:00Z",
		"platforms": []string{"linux/amd64"},
		"images": map[string]any{"api": img(1, "ghcr.io/rdlultra/api"), "web": img(2, "ghcr.io/rdlultra/web"),
			"agent": img(3, "ghcr.io/rdlultra/agent"), "backup": img(4, "ghcr.io/rdlultra/backup"),
			"migrate": img(10, "ghcr.io/rdlultra/migrate")},
		"thirdParty": map[string]any{"postgres": img(5, "postgres"), "valkey": img(6, "valkey/valkey"), "seaweedfs": img(7, "chrislusf/seaweedfs"),
			"caddy": img(8, "caddy"), "socketProxy": img(9, "tecnativa/docker-socket-proxy")},
		"changelog":      map[string]string{"tr": "Değişiklikler", "en": "Changes", "az": "Dəyişikliklər"},
		"migrationNotes": map[string]string{"tr": "", "en": "", "az": ""},
		"signing":        signing,
	}
	b, err := json.MarshalIndent(m, "", "  ")
	if err != nil {
		t.Fatal(err)
	}
	return b
}

type signer struct {
	key    *ecdsa.PrivateKey
	pubPEM []byte
}

func newSigner(t *testing.T) *signer {
	t.Helper()
	k, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	der, _ := x509.MarshalPKIXPublicKey(&k.PublicKey)
	return &signer{key: k, pubPEM: pem.EncodeToMemory(&pem.Block{Type: "PUBLIC KEY", Bytes: der})}
}

// bundle builds a Sigstore v0.3 bundle the way `cosign sign-blob --bundle` writes it (message signature + an
// optional hashedrekord tlog entry).
func (s *signer) bundle(t *testing.T, msg []byte, tlog bool) []byte {
	t.Helper()
	d := sha256.Sum256(msg)
	sig, err := ecdsa.SignASN1(rand.Reader, s.key, d[:])
	if err != nil {
		t.Fatal(err)
	}
	b := map[string]any{
		"mediaType": "application/vnd.dev.sigstore.bundle.v0.3+json",
		"messageSignature": map[string]any{
			"messageDigest": map[string]string{"algorithm": "SHA2_256", "digest": base64.StdEncoding.EncodeToString(d[:])},
			"signature":     base64.StdEncoding.EncodeToString(sig),
		},
		"verificationMaterial": map[string]any{"tlogEntries": []any{}},
	}
	if tlog {
		body, _ := json.Marshal(map[string]any{"apiVersion": "0.0.1", "kind": "hashedrekord", "spec": map[string]any{
			"data":      map[string]any{"hash": map[string]string{"algorithm": "sha256", "value": hex.EncodeToString(d[:])}},
			"signature": map[string]any{"content": base64.StdEncoding.EncodeToString(sig), "publicKey": map[string]string{"content": base64.StdEncoding.EncodeToString(s.pubPEM)}},
		}})
		b["verificationMaterial"] = map[string]any{"tlogEntries": []any{map[string]any{
			"integratedTime": "1764583200", "kindVersion": map[string]string{"kind": "hashedrekord", "version": "0.0.1"},
			"canonicalizedBody": base64.StdEncoding.EncodeToString(body)}}}
	}
	out, _ := json.Marshal(b)
	return out
}

func TestVerifyManifest(t *testing.T) {
	s := newSigner(t)
	sum := sha256.Sum256(s.pubPEM)
	m := testManifest(t, "1.3.0", "1.2.0", false, hex.EncodeToString(sum[:]))
	got, info, err := VerifyManifest(m, s.bundle(t, m, false), s.pubPEM)
	if err != nil {
		t.Fatal(err)
	}
	if got.Version != "1.3.0" || !info.Verified || info.KeyMatches == nil || !*info.KeyMatches {
		t.Fatalf("unexpected %+v %+v", got, info)
	}
	if im, _ := got.Image("postgres"); im.Digest != digest(5) {
		t.Fatalf("third-party image: %+v", im)
	}
}

func TestVerifyRejectsTampering(t *testing.T) {
	s := newSigner(t)
	m := testManifest(t, "1.3.0", "1.2.0", false, "")
	b := s.bundle(t, m, false)
	cases := map[string]func() ([]byte, []byte, []byte){
		"changed digest": func() ([]byte, []byte, []byte) {
			return []byte(strings.Replace(string(m), digest(1), digest(42), 1)), b, s.pubPEM
		},
		"other key": func() ([]byte, []byte, []byte) { return m, b, newSigner(t).pubPEM },
		"bundle for other content": func() ([]byte, []byte, []byte) {
			other := testManifest(t, "1.3.1", "1.2.0", false, "")
			return m, s.bundle(t, other, false), s.pubPEM
		},
		"empty bundle": func() ([]byte, []byte, []byte) { return m, []byte(`{}`), s.pubPEM },
		"garbage":      func() ([]byte, []byte, []byte) { return m, []byte(`not json`), s.pubPEM },
		"bad signature": func() ([]byte, []byte, []byte) {
			return m, []byte(strings.Replace(string(b), `"signature":"M`, `"signature":"N`, 1)), s.pubPEM
		},
	}
	for name, c := range cases {
		t.Run(name, func(t *testing.T) {
			mm, bb, k := c()
			if _, _, err := VerifyManifest(mm, bb, k); err == nil {
				t.Fatal("tampered manifest accepted")
			}
		})
	}
}

func TestTransparencyLogRequirement(t *testing.T) {
	s := newSigner(t)
	m := testManifest(t, "1.3.0", "1.2.0", true, "")
	if _, _, err := VerifyManifest(m, s.bundle(t, m, false), s.pubPEM); !errors.Is(err, ErrSignature) {
		t.Fatalf("manifest requiring a tlog entry accepted without one: %v", err)
	}
	_, info, err := VerifyManifest(m, s.bundle(t, m, true), s.pubPEM)
	if err != nil || !info.TlogEntry || info.TlogIntegrated == "" {
		t.Fatalf("tlog bundle rejected: %v %+v", err, info)
	}
	// a tlog entry of another key does not count
	other := newSigner(t)
	ob := other.bundle(t, m, true)
	var ov map[string]any
	_ = json.Unmarshal(ob, &ov)
	var mine map[string]any
	_ = json.Unmarshal(s.bundle(t, m, false), &mine)
	mine["verificationMaterial"] = ov["verificationMaterial"]
	mixed, _ := json.Marshal(mine)
	if _, _, err := VerifyManifest(m, mixed, s.pubPEM); err == nil {
		t.Fatal("tlog entry of another key accepted")
	}
}

// TestCosignFixture verifies a bundle written by the real `cosign sign-blob --bundle` (v3, throw-away key from the
// O5 lab) when the fixture is present.
func TestCosignFixture(t *testing.T) {
	m, err1 := os.ReadFile("testdata/release.json")
	b, err2 := os.ReadFile("testdata/release.json.sigstore.json")
	k, err3 := os.ReadFile("testdata/cosign.pub")
	if err1 != nil || err2 != nil || err3 != nil {
		t.Skip("no cosign fixture")
	}
	got, info, err := VerifyManifest(m, b, k)
	if err != nil {
		t.Fatalf("real cosign bundle rejected: %v", err)
	}
	if !info.Verified || got.Schema != Schema {
		t.Fatalf("unexpected %+v", info)
	}
	tampered := []byte(strings.Replace(string(m), `"version"`, `"version" `, 1))
	if _, _, err := VerifyManifest(tampered, b, k); err == nil {
		t.Fatal("tampered fixture accepted")
	}
}

func TestParseValidation(t *testing.T) {
	good := string(testManifest(t, "1.3.0", "1.2.0", false, ""))
	bad := map[string]string{
		"schema":        strings.Replace(good, Schema, "rdlultra.release/v2", 1),
		"version":       strings.Replace(good, `"version": "1.3.0"`, `"version": "1.3"`, 1),
		"minFrom":       strings.Replace(good, `"minFromVersion": "1.2.0"`, `"minFromVersion": "1.3.0"`, 1),
		"digest":        strings.Replace(good, digest(1), "sha256:abc", 1),
		"ref with @":    strings.Replace(good, `"ref": "ghcr.io/rdlultra/api"`, `"ref": "ghcr.io/rdlultra/api@x"`, 1),
		"missing image": strings.Replace(good, `"caddy":`, `"kaddy":`, 1),
		"channel":       strings.Replace(good, `"channel": "stable"`, `"channel": "beta"`, 1),
	}
	for name, m := range bad {
		if _, err := Parse([]byte(m)); err == nil {
			t.Errorf("%s: invalid manifest accepted", name)
		}
	}
}

func TestEligibility(t *testing.T) {
	m := &Manifest{Version: "1.3.0", MinFromVersion: "1.2.0", Platforms: []string{"linux/amd64"}}
	cases := []struct {
		cur, reason string
	}{
		{"1.2.0", ""}, {"1.2.7", ""}, {"1.3.0", "not_newer"}, {"1.4.0", "not_newer"}, {"1.1.9", "version_window"},
		{"0.9.0", "version_window"}, {"unknown", "current_unknown"},
	}
	for _, c := range cases {
		ok, reason := Eligibility(c.cur, m, "amd64")
		if reason != c.reason || ok != (c.reason == "") {
			t.Errorf("%s → 1.3.0: got %v %q, want %q", c.cur, ok, reason, c.reason)
		}
	}
	if ok, r := Eligibility("1.2.0", m, "arm64"); ok || r != "platform" {
		t.Errorf("arm64: %v %s", ok, r)
	}
	m2 := &Manifest{Version: "1.3.5", MinFromVersion: "1.3.2"}
	if ok, r := Eligibility("1.3.1", m2, ""); ok || r != "min_from" {
		t.Errorf("min_from: %v %s", ok, r)
	}
	if !IsPatch("1.3.1", "1.3.5") || IsPatch("1.3.1", "1.4.0") || IsPatch("1.3.5", "1.3.1") {
		t.Error("IsPatch")
	}
}

func TestImageRefAndLocalIDs(t *testing.T) {
	im := Image{Ref: "ghcr.io/rdlultra/api", Digest: digest(1), Platforms: map[string]Platform{"amd64": {ManifestDigest: digest(101), ConfigDigest: digest(201)}}}
	if got := ImageRef(im, ""); got != "ghcr.io/rdlultra/api@"+digest(1) {
		t.Error(got)
	}
	if got := ImageRef(im, "mirror.local:5000/"); got != "mirror.local:5000/api@"+digest(1) {
		t.Error(got)
	}
	for _, id := range []string{digest(1), digest(101), digest(201)} {
		if !LocalIDMatches(im, "amd64", id) {
			t.Errorf("%s should match", id)
		}
	}
	if LocalIDMatches(im, "amd64", digest(7)) || LocalIDMatches(im, "arm64", digest(201)) || LocalIDMatches(im, "amd64", "") {
		t.Error("foreign id matched")
	}
}

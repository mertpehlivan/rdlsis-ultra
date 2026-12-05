// Package release verifies and interprets signed release manifests (schema rdlultra.release/v1, infra/release).
//
// Trust root (K29): the release public key installed by install.sh at /opt/rdlultra/config/cosign.pub — the same key
// install.sh verifies the manifest with. The manifest is signed in CI with `cosign sign-blob --bundle` (Sigstore
// bundle, infra/release/sign-manifest.sh); this package checks exactly that signature with the standard library:
// the bundle's message digest must be the SHA-256 of the manifest bytes and its signature must verify with the
// public key. When the manifest says it was recorded in the transparency log, the bundle must carry a hashedrekord
// entry binding the same digest, signature and key (the inclusion proof itself is checked by install.sh and
// verify-release.sh with cosign; the agent has no network path to the Sigstore trust root). Every image is then
// run only by the digest (or, offline, the content-addressed image id) this verified manifest names.
package release

import (
	"bytes"
	"crypto"
	"crypto/ecdsa"
	"crypto/ed25519"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/sha512"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"regexp"
	"strconv"
	"strings"
	"time"
)

// Schema of the release manifest.
const Schema = "rdlultra.release/v1"

// MaxManifestBytes bounds a manifest or bundle read from the network or an offline bundle.
const MaxManifestBytes = 1 << 20

// OurImages are the images built by the release pipeline; ThirdParty the pinned upstream images (lib.sh).
var (
	OurImages  = []string{"api", "web", "agent", "backup", "migrate"}
	ThirdParty = []string{"postgres", "valkey", "seaweedfs", "caddy", "socketProxy"}
	// EnvKey maps a manifest image key to its line in ultra.env (install.sh render_config).
	EnvKey = map[string]string{
		"api": "API_IMAGE", "web": "WEB_IMAGE", "agent": "AGENT_IMAGE", "backup": "BACKUP_IMAGE", "migrate": "MIGRATE_IMAGE",
		"postgres": "POSTGRES_IMAGE", "valkey": "VALKEY_IMAGE", "seaweedfs": "SEAWEEDFS_IMAGE",
		"caddy": "CADDY_IMAGE", "socketProxy": "SOCKET_PROXY_IMAGE",
	}
)

var (
	semverRe = regexp.MustCompile(`^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$`)
	digestRe = regexp.MustCompile(`^sha256:[0-9a-f]{64}$`)
	refRe    = regexp.MustCompile(`^[a-z0-9][a-z0-9._:/-]{0,254}$`)
)

// Platform digests of one image for one architecture.
type Platform struct {
	ManifestDigest string `json:"manifestDigest"`
	ConfigDigest   string `json:"configDigest"`
}

// Image is one pinned image of the manifest.
type Image struct {
	Ref       string              `json:"ref"`
	Digest    string              `json:"digest"`
	Tag       string              `json:"tag"`
	SourceTag string              `json:"sourceTag,omitempty"`
	Platforms map[string]Platform `json:"platforms"`
}

// Notes are Markdown texts in the three panel languages.
type Notes struct {
	TR string `json:"tr"`
	EN string `json:"en"`
	AZ string `json:"az"`
}

// Empty reports notes without content.
func (n Notes) Empty() bool {
	return strings.TrimSpace(n.TR+n.EN+n.AZ) == ""
}

// Manifest is rdlultra.release/v1.
type Manifest struct {
	Schema         string           `json:"schema"`
	Version        string           `json:"version"`
	Channel        string           `json:"channel"`
	MinFromVersion string           `json:"minFromVersion"`
	ReleasedAt     string           `json:"releasedAt"`
	Source         map[string]any   `json:"source,omitempty"`
	Platforms      []string         `json:"platforms"`
	Images         map[string]Image `json:"images"`
	ThirdParty     map[string]Image `json:"thirdParty"`
	Changelog      Notes            `json:"changelog"`
	MigrationNotes Notes            `json:"migrationNotes"`
	Signing        struct {
		CosignVersion   string `json:"cosignVersion"`
		TransparencyLog bool   `json:"transparencyLog"`
		PublicKeySha256 string `json:"publicKeySha256,omitempty"`
	} `json:"signing"`
	Installer *struct {
		Version string `json:"version"`
		SHA256  string `json:"sha256"`
	} `json:"installer,omitempty"`
}

// Image returns an image of either group by key.
func (m *Manifest) Image(key string) (Image, bool) {
	if im, ok := m.Images[key]; ok {
		return im, true
	}
	im, ok := m.ThirdParty[key]
	return im, ok
}

// Keys lists every image key in install order.
func Keys() []string {
	return append(append([]string{}, OurImages...), ThirdParty...)
}

// Parse decodes and validates a manifest (the bytes must already be signature-verified by the caller).
func Parse(b []byte) (*Manifest, error) {
	if len(b) > MaxManifestBytes {
		return nil, errors.New("manifest larger than 1 MiB")
	}
	var m Manifest
	dec := json.NewDecoder(bytes.NewReader(b))
	if err := dec.Decode(&m); err != nil {
		return nil, fmt.Errorf("manifest is not valid JSON: %w", err)
	}
	if m.Schema != Schema {
		return nil, fmt.Errorf("unknown manifest schema %q", m.Schema)
	}
	if !IsSemver(m.Version) {
		return nil, fmt.Errorf("version %q is not X.Y.Z", m.Version)
	}
	if m.Channel != "stable" && m.Channel != "lts" {
		return nil, fmt.Errorf("channel %q is not stable or lts", m.Channel)
	}
	if !IsSemver(m.MinFromVersion) || Compare(m.MinFromVersion, m.Version) >= 0 {
		return nil, fmt.Errorf("minFromVersion %q must be X.Y.Z and lower than %s", m.MinFromVersion, m.Version)
	}
	check := func(group string, keys []string, set map[string]Image) error {
		for _, k := range keys {
			im, ok := set[k]
			if !ok {
				return fmt.Errorf("%s.%s missing", group, k)
			}
			if !digestRe.MatchString(im.Digest) {
				return fmt.Errorf("%s.%s: digest %q is not sha256:<64 hex>", group, k, im.Digest)
			}
			if !refRe.MatchString(im.Ref) || strings.Contains(im.Ref, "@") || strings.Contains(im.Ref, "..") {
				return fmt.Errorf("%s.%s: invalid image reference %q", group, k, im.Ref)
			}
			for a, p := range im.Platforms {
				if !digestRe.MatchString(p.ConfigDigest) || (p.ManifestDigest != "" && !digestRe.MatchString(p.ManifestDigest)) {
					return fmt.Errorf("%s.%s: bad platform digests for %s", group, k, a)
				}
			}
		}
		return nil
	}
	if err := check("images", OurImages, m.Images); err != nil {
		return nil, err
	}
	if err := check("thirdParty", ThirdParty, m.ThirdParty); err != nil {
		return nil, err
	}
	for _, n := range []string{m.Changelog.TR, m.Changelog.EN, m.Changelog.AZ, m.MigrationNotes.TR, m.MigrationNotes.EN, m.MigrationNotes.AZ} {
		if len(n) > 65536 {
			return nil, errors.New("release note longer than 64 KiB")
		}
	}
	return &m, nil
}

// HasPlatform reports whether the release has images for linux/<arch> (amd64|arm64).
func (m *Manifest) HasPlatform(arch string) bool {
	if len(m.Platforms) == 0 {
		return true
	}
	for _, p := range m.Platforms {
		if p == "linux/"+arch {
			return true
		}
	}
	return false
}

// ---- versions

// IsSemver reports X.Y.Z without pre-release or build suffix.
func IsSemver(v string) bool { return semverRe.MatchString(v) }

func parts(v string) [3]int {
	var out [3]int
	for i, s := range strings.SplitN(v, ".", 3) {
		if i < 3 {
			out[i], _ = strconv.Atoi(s)
		}
	}
	return out
}

// Compare returns -1, 0 or 1.
func Compare(a, b string) int {
	pa, pb := parts(a), parts(b)
	for i := 0; i < 3; i++ {
		if pa[i] < pb[i] {
			return -1
		}
		if pa[i] > pb[i] {
			return 1
		}
	}
	return 0
}

// IsPatch reports an update that changes only the patch number (auto-update candidates, §6.7).
func IsPatch(from, to string) bool {
	pf, pt := parts(from), parts(to)
	return pf[0] == pt[0] && pf[1] == pt[1] && pt[2] > pf[2]
}

// Eligibility of a direct update from the installed version (kurulum-yonetimi §6: N-1 → N, same major, minor +0/+1,
// and not older than the release's minFromVersion).
func Eligibility(current string, m *Manifest, arch string) (ok bool, reason string) {
	if !IsSemver(current) {
		return false, "current_unknown"
	}
	if Compare(m.Version, current) <= 0 {
		return false, "not_newer"
	}
	pc, pt := parts(current), parts(m.Version)
	if pc[0] != pt[0] || pt[1]-pc[1] > 1 {
		return false, "version_window"
	}
	if Compare(current, m.MinFromVersion) < 0 {
		return false, "min_from"
	}
	if arch != "" && !m.HasPlatform(arch) {
		return false, "platform"
	}
	return true, ""
}

// ---- signature (Sigstore bundle from `cosign sign-blob --bundle`)

// SignatureInfo describes a verified manifest signature.
type SignatureInfo struct {
	Verified        bool   `json:"verified"`
	KeySHA256       string `json:"keySha256"`
	TransparencyLog bool   `json:"transparencyLog"`
	TlogEntry       bool   `json:"tlogEntry"`
	TlogIntegrated  string `json:"tlogIntegratedTime,omitempty"`
	KeyMatches      *bool  `json:"keyMatchesManifest,omitempty"`
}

type bundleJSON struct {
	MediaType            string `json:"mediaType"`
	VerificationMaterial struct {
		TlogEntries []struct {
			IntegratedTime    string `json:"integratedTime"`
			CanonicalizedBody string `json:"canonicalizedBody"`
			KindVersion       struct {
				Kind string `json:"kind"`
			} `json:"kindVersion"`
		} `json:"tlogEntries"`
	} `json:"verificationMaterial"`
	MessageSignature *struct {
		MessageDigest struct {
			Algorithm string `json:"algorithm"`
			Digest    string `json:"digest"`
		} `json:"messageDigest"`
		Signature string `json:"signature"`
	} `json:"messageSignature"`
	// legacy cosign v2 bundle
	Base64Signature string `json:"base64Signature"`
	RekorBundle     *struct {
		Payload struct {
			Body           string `json:"body"`
			IntegratedTime int64  `json:"integratedTime"`
		} `json:"Payload"`
	} `json:"rekorBundle"`
}

// ErrSignature marks a manifest whose signature does not verify (never run anything from it).
var ErrSignature = errors.New("release manifest signature is not valid")

// ParsePublicKey reads a PEM public key (ECDSA, RSA or Ed25519, as cosign generate-key-pair writes it).
func ParsePublicKey(pemBytes []byte) (crypto.PublicKey, error) {
	blk, _ := pem.Decode(pemBytes)
	if blk == nil || !strings.Contains(blk.Type, "PUBLIC KEY") {
		return nil, errors.New("not a PEM public key")
	}
	return x509.ParsePKIXPublicKey(blk.Bytes)
}

// Verify checks the Sigstore bundle of manifest bytes against the release public key. tlogRequired: the manifest
// declares transparency-log signing, so the bundle must contain a matching hashedrekord entry.
func Verify(manifest, bundle, pubPEM []byte, tlogRequired bool) (*SignatureInfo, error) {
	pub, err := ParsePublicKey(pubPEM)
	if err != nil {
		return nil, fmt.Errorf("release public key: %w", err)
	}
	if len(bundle) > MaxManifestBytes {
		return nil, fmt.Errorf("%w: signature bundle larger than 1 MiB", ErrSignature)
	}
	var b bundleJSON
	if err := json.Unmarshal(bundle, &b); err != nil {
		return nil, fmt.Errorf("%w: bundle is not valid JSON", ErrSignature)
	}
	digest := sha256.Sum256(manifest)
	var sig []byte
	switch {
	case b.MessageSignature != nil:
		if b.MessageSignature.MessageDigest.Digest != "" {
			if b.MessageSignature.MessageDigest.Algorithm != "SHA2_256" {
				return nil, fmt.Errorf("%w: unsupported digest algorithm %s", ErrSignature, b.MessageSignature.MessageDigest.Algorithm)
			}
			d, err := base64.StdEncoding.DecodeString(b.MessageSignature.MessageDigest.Digest)
			if err != nil || !bytes.Equal(d, digest[:]) {
				return nil, fmt.Errorf("%w: the bundle was made for different content", ErrSignature)
			}
		}
		sig, err = base64.StdEncoding.DecodeString(b.MessageSignature.Signature)
	case b.Base64Signature != "":
		sig, err = base64.StdEncoding.DecodeString(b.Base64Signature)
	default:
		return nil, fmt.Errorf("%w: the bundle carries no message signature", ErrSignature)
	}
	if err != nil || len(sig) == 0 {
		return nil, fmt.Errorf("%w: signature is not base64", ErrSignature)
	}
	if !verifySig(pub, manifest, digest[:], sig) {
		return nil, ErrSignature
	}
	der, _ := x509.MarshalPKIXPublicKey(pub)
	kd := sha256.Sum256(der)
	info := &SignatureInfo{Verified: true, KeySHA256: hex.EncodeToString(kd[:]), TransparencyLog: tlogRequired}
	// transparency log: the entry must bind this digest, this signature and this key
	var bodies []string
	var times []string
	for _, e := range b.VerificationMaterial.TlogEntries {
		bodies = append(bodies, e.CanonicalizedBody)
		times = append(times, e.IntegratedTime)
	}
	if b.RekorBundle != nil && b.RekorBundle.Payload.Body != "" {
		bodies = append(bodies, b.RekorBundle.Payload.Body)
		times = append(times, strconv.FormatInt(b.RekorBundle.Payload.IntegratedTime, 10))
	}
	for i, body := range bodies {
		if tlogBodyMatches(body, digest[:], sig, pub) {
			info.TlogEntry = true
			if sec, err := strconv.ParseInt(times[i], 10, 64); err == nil && sec > 0 {
				info.TlogIntegrated = time.Unix(sec, 0).UTC().Format(time.RFC3339)
			}
			break
		}
	}
	if tlogRequired && !info.TlogEntry {
		return nil, fmt.Errorf("%w: the manifest requires a transparency-log entry and the bundle has none for this signature", ErrSignature)
	}
	return info, nil
}

func verifySig(pub crypto.PublicKey, msg, digest, sig []byte) bool {
	switch k := pub.(type) {
	case *ecdsa.PublicKey:
		switch k.Curve.Params().BitSize {
		case 256:
			return ecdsa.VerifyASN1(k, digest, sig)
		case 384:
			d := sha512.Sum384(msg)
			return ecdsa.VerifyASN1(k, d[:], sig)
		case 521:
			d := sha512.Sum512(msg)
			return ecdsa.VerifyASN1(k, d[:], sig)
		}
	case *rsa.PublicKey:
		if rsa.VerifyPKCS1v15(k, crypto.SHA256, digest, sig) == nil {
			return true
		}
		return rsa.VerifyPSS(k, crypto.SHA256, digest, sig, nil) == nil
	case ed25519.PublicKey:
		return ed25519.Verify(k, msg, sig)
	}
	return false
}

// tlogBodyMatches decodes a hashedrekord body and compares hash, signature and key.
func tlogBodyMatches(b64 string, digest, sig []byte, pub crypto.PublicKey) bool {
	raw, err := base64.StdEncoding.DecodeString(b64)
	if err != nil {
		return false
	}
	var body struct {
		Kind string `json:"kind"`
		Spec struct {
			Data struct {
				Hash struct {
					Algorithm string `json:"algorithm"`
					Value     string `json:"value"`
				} `json:"hash"`
			} `json:"data"`
			Signature struct {
				Content   string `json:"content"`
				PublicKey struct {
					Content string `json:"content"`
				} `json:"publicKey"`
			} `json:"signature"`
		} `json:"spec"`
	}
	if json.Unmarshal(raw, &body) != nil || body.Kind != "hashedrekord" {
		return false
	}
	if body.Spec.Data.Hash.Algorithm != "sha256" || !strings.EqualFold(body.Spec.Data.Hash.Value, hex.EncodeToString(digest)) {
		return false
	}
	s, err := base64.StdEncoding.DecodeString(body.Spec.Signature.Content)
	if err != nil || !bytes.Equal(s, sig) {
		return false
	}
	kp, err := base64.StdEncoding.DecodeString(body.Spec.Signature.PublicKey.Content)
	if err != nil {
		return false
	}
	k, err := ParsePublicKey(kp)
	if err != nil {
		return false
	}
	a, _ := x509.MarshalPKIXPublicKey(pub)
	c, _ := x509.MarshalPKIXPublicKey(k)
	return bytes.Equal(a, c)
}

// VerifyManifest is Verify followed by Parse and the tlog requirement taken from the signed manifest itself.
func VerifyManifest(manifest, bundle, pubPEM []byte) (*Manifest, *SignatureInfo, error) {
	// the tlog flag lives inside the manifest; read it only after a first verification without it, then re-check
	info, err := Verify(manifest, bundle, pubPEM, false)
	if err != nil {
		return nil, nil, err
	}
	m, err := Parse(manifest)
	if err != nil {
		return nil, nil, err
	}
	if m.Signing.TransparencyLog && !info.TlogEntry {
		return nil, nil, fmt.Errorf("%w: the manifest requires a transparency-log entry and the bundle has none for this signature", ErrSignature)
	}
	info.TransparencyLog = m.Signing.TransparencyLog
	if m.Signing.PublicKeySha256 != "" {
		sum := sha256.Sum256(pubPEM)
		match := strings.EqualFold(hex.EncodeToString(sum[:]), m.Signing.PublicKeySha256)
		info.KeyMatches = &match
	}
	return m, info, nil
}

// ImageRef is the pinned reference to run: <repo>@<digest>, with the repository moved to a mirror when the
// installation uses one (install.sh --registry: <mirror>/<last path segment>).
func ImageRef(im Image, mirror string) string {
	repo := im.Ref
	if mirror != "" {
		repo = strings.TrimRight(mirror, "/") + "/" + repo[strings.LastIndex(repo, "/")+1:]
	}
	return repo + "@" + im.Digest
}

// LocalIDMatches reports whether a loaded image id is one of the content addresses the signed manifest names for the
// architecture (configDigest: classic image store; manifestDigest or the index digest: containerd image store).
func LocalIDMatches(im Image, arch, id string) bool {
	if id == "" {
		return false
	}
	if id == im.Digest {
		return true
	}
	if p, ok := im.Platforms[arch]; ok {
		return id == p.ConfigDigest || (p.ManifestDigest != "" && id == p.ManifestDigest)
	}
	return false
}

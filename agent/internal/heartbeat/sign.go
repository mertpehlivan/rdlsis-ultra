package heartbeat

import (
	"crypto/ed25519"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"fmt"
	"os"
	"strconv"
	"strings"
	"time"
)

// Request signature (agent-protocol §5.11). Every heartbeat is signed with the installation's own ed25519 key; the
// board enrolls the public key of an installation id on its first valid request (trust on first use) and from then
// on accepts that id only with the same key, so nobody can overwrite another installation's state without its key.
//
//	X-Ultra-Installation: <installationId>
//	X-Ultra-Timestamp:    <unix seconds>
//	X-Ultra-Public-Key:   base64(32-byte ed25519 public key)
//	X-Ultra-Signature:    base64(ed25519(SigningInput))
//
// SigningInput = "rdlultra.heartbeat.sig/v1\n" + installationId + "\n" + timestamp + "\n" + hex(sha256(body)).

// Header names.
const (
	HeaderInstallation = "X-Ultra-Installation"
	HeaderTimestamp    = "X-Ultra-Timestamp"
	HeaderPublicKey    = "X-Ultra-Public-Key"
	HeaderSignature    = "X-Ultra-Signature"
)

// MaxClockSkew is the accepted difference between the request timestamp and the board's clock.
const MaxClockSkew = 15 * time.Minute

// SigningInput returns the signed bytes.
func SigningInput(installationID string, ts int64, body []byte) []byte {
	sum := sha256.Sum256(body)
	return []byte("rdlultra.heartbeat.sig/v1\n" + installationID + "\n" + strconv.FormatInt(ts, 10) + "\n" + hex.EncodeToString(sum[:]))
}

// Headers signs body and returns the four request headers.
func Headers(priv ed25519.PrivateKey, installationID string, ts time.Time, body []byte) map[string]string {
	unix := ts.Unix()
	sig := ed25519.Sign(priv, SigningInput(installationID, unix, body))
	return map[string]string{
		HeaderInstallation: installationID,
		HeaderTimestamp:    strconv.FormatInt(unix, 10),
		HeaderPublicKey:    base64.StdEncoding.EncodeToString(priv.Public().(ed25519.PublicKey)),
		HeaderSignature:    base64.StdEncoding.EncodeToString(sig),
	}
}

// Signature errors (stable codes for the board's answers).
var (
	ErrUnsigned     = errors.New("unsigned")
	ErrBadSignature = errors.New("signature_invalid")
	ErrClockSkew    = errors.New("timestamp_out_of_range")
)

// VerifyRequest checks the headers of a request against its body and returns the public key that signed it.
// get returns a header value.
func VerifyRequest(get func(string) string, body []byte, now time.Time) (ed25519.PublicKey, string, error) {
	id, tsText, keyText, sigText := get(HeaderInstallation), get(HeaderTimestamp), get(HeaderPublicKey), get(HeaderSignature)
	if id == "" || tsText == "" || keyText == "" || sigText == "" {
		return nil, "", ErrUnsigned
	}
	ts, err := strconv.ParseInt(tsText, 10, 64)
	if err != nil {
		return nil, "", ErrBadSignature
	}
	if d := now.Sub(time.Unix(ts, 0)); d > MaxClockSkew || d < -MaxClockSkew {
		return nil, "", ErrClockSkew
	}
	key, err := base64.StdEncoding.DecodeString(keyText)
	if err != nil || len(key) != ed25519.PublicKeySize {
		return nil, "", ErrBadSignature
	}
	sig, err := base64.StdEncoding.DecodeString(sigText)
	if err != nil || len(sig) != ed25519.SignatureSize {
		return nil, "", ErrBadSignature
	}
	if !ed25519.Verify(key, SigningInput(id, ts, body), sig) {
		return nil, "", ErrBadSignature
	}
	return ed25519.PublicKey(key), id, nil
}

// KeyFingerprint is the short display form of a public key ("sha256:" + first 16 hex chars).
func KeyFingerprint(pub ed25519.PublicKey) string {
	sum := sha256.Sum256(pub)
	return "sha256:" + hex.EncodeToString(sum[:8])
}

// LoadOrCreateKey reads the installation's signing key (base64 of the 32-byte seed) or creates it (0600). The key is
// random and independent of the domain, addresses and every other secret.
func LoadOrCreateKey(path string) (ed25519.PrivateKey, bool, error) {
	if b, err := os.ReadFile(path); err == nil {
		seed, err := base64.StdEncoding.DecodeString(strings.TrimSpace(string(b)))
		if err != nil || len(seed) != ed25519.SeedSize {
			return nil, false, fmt.Errorf("%s: not a base64 ed25519 seed", path)
		}
		return ed25519.NewKeyFromSeed(seed), false, nil
	} else if !errors.Is(err, os.ErrNotExist) {
		return nil, false, err
	}
	seed := make([]byte, ed25519.SeedSize)
	if _, err := rand.Read(seed); err != nil {
		return nil, false, err
	}
	f, err := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o600)
	if err != nil {
		if errors.Is(err, os.ErrExist) {
			return LoadOrCreateKey(path) // created concurrently
		}
		return nil, false, err
	}
	if _, err := f.WriteString(base64.StdEncoding.EncodeToString(seed) + "\n"); err != nil {
		f.Close()
		os.Remove(path)
		return nil, false, err
	}
	if err := f.Sync(); err != nil {
		f.Close()
		return nil, false, err
	}
	if err := f.Close(); err != nil {
		return nil, false, err
	}
	return ed25519.NewKeyFromSeed(seed), true, nil
}

package ops

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/hmac"
	"crypto/pbkdf2"
	"crypto/rand"
	"crypto/sha256"
	"encoding/binary"
	"errors"
	"fmt"
)

// Passphrase encryption of the migration package's secrets (O7, agent-protocol §5.9) — standard library only (K32:
// no third-party crypto in the agent):
//
//	key material = PBKDF2-HMAC-SHA256(passphrase, salt[16], MigrationKDFIterations, 64 bytes)
//	encKey = km[0:32]   AES-256-GCM key of the secrets stream
//	macKey = km[32:64]  HMAC-SHA256 key of manifest.json (manifest.hmac) and of the key check value
//	keyCheck = HMAC(macKey, "rdlultra-migration/v1 keycheck")[0:16]  stored in the manifest: tells a wrong
//	           passphrase apart from a tampered package before anything else is read
//
// secrets.enc = "RDLUMIG1" || chunk*, the STREAM construction (as in age): the plaintext is cut into 64 KiB chunks,
// chunk i is sealed with nonce = uint88_be(i) || final-flag (0x01 on the last chunk, else 0x00) and AAD = the magic.
// Reordering, truncation and appending are all detected. The key is unique per package (random salt), so counter
// nonces never repeat.

// MigrationKDFIterations of new packages (OWASP 2023 guidance for PBKDF2-HMAC-SHA256); tests lower it.
var MigrationKDFIterations = 600000

const (
	migMagic         = "RDLUMIG1"
	migChunk         = 64 << 10
	migKeyCheckLabel = "rdlultra-migration/v1 keycheck"
)

var (
	// ErrWrongPassphrase: the key check value does not match (or the KDF parameters were altered).
	ErrWrongPassphrase = errors.New("wrong passphrase (or a damaged package header)")
	// ErrTampered: authenticated data does not verify.
	ErrTampered = errors.New("the package was modified or is damaged")
)

type migKeys struct {
	enc, mac []byte
}

func deriveMigrationKeys(passphrase string, salt []byte, iterations int) (*migKeys, error) {
	if iterations < 100000 || iterations > 10000000 || len(salt) < 16 {
		return nil, ErrWrongPassphrase
	}
	km, err := pbkdf2.Key(sha256.New, passphrase, salt, iterations, 64)
	if err != nil {
		return nil, err
	}
	return &migKeys{enc: km[:32], mac: km[32:]}, nil
}

func (k *migKeys) hmac(b []byte) []byte {
	m := hmac.New(sha256.New, k.mac)
	m.Write(b)
	return m.Sum(nil)
}

func (k *migKeys) keyCheck() []byte { return k.hmac([]byte(migKeyCheckLabel))[:16] }

func migNonce(i uint64, final bool) []byte {
	n := make([]byte, 12)
	binary.BigEndian.PutUint64(n[3:11], i)
	if final {
		n[11] = 1
	}
	return n
}

// sealStream encrypts plain into the secrets.enc format.
func sealStream(key, plain []byte) ([]byte, error) {
	blk, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	g, err := cipher.NewGCM(blk)
	if err != nil {
		return nil, err
	}
	out := append(make([]byte, 0, len(plain)+len(plain)/migChunk*16+64), migMagic...)
	for i := uint64(0); ; i++ {
		n := min(migChunk, len(plain))
		final := n == len(plain)
		out = g.Seal(out, migNonce(i, final), plain[:n], []byte(migMagic))
		plain = plain[n:]
		if final {
			return out, nil
		}
	}
}

// openStream decrypts and authenticates the secrets.enc format.
func openStream(key, data []byte) ([]byte, error) {
	if len(data) < len(migMagic) || string(data[:len(migMagic)]) != migMagic {
		return nil, ErrTampered
	}
	blk, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	g, err := cipher.NewGCM(blk)
	if err != nil {
		return nil, err
	}
	data = data[len(migMagic):]
	var out []byte
	for i := uint64(0); ; i++ {
		n := min(migChunk+g.Overhead(), len(data))
		if n < g.Overhead() {
			return nil, ErrTampered
		}
		final := n == len(data)
		pt, err := g.Open(nil, migNonce(i, final), data[:n], []byte(migMagic))
		if err != nil {
			return nil, ErrTampered
		}
		out = append(out, pt...)
		data = data[n:]
		if final {
			return out, nil
		}
	}
}

func randomBytes(n int) ([]byte, error) {
	b := make([]byte, n)
	if _, err := rand.Read(b); err != nil {
		return nil, fmt.Errorf("random: %w", err)
	}
	return b, nil
}

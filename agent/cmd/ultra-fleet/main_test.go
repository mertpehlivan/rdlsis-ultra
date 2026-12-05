package main

import (
	"bytes"
	"path/filepath"
	"strings"
	"testing"

	"rdlultra.net/agent/internal/fleet"
	"rdlultra.net/agent/internal/fsutil"
)

func TestOperatorInit(t *testing.T) {
	old := fsutil.ForbiddenSecretRoots
	fsutil.ForbiddenSecretRoots = nil // t.TempDir lives below /tmp
	t.Cleanup(func() { fsutil.ForbiddenSecretRoots = old })
	p := filepath.Join(t.TempDir(), "operator.json")
	var out bytes.Buffer
	if rc := operatorCmd([]string{"init", "--user", "ops", "--out", p}, strings.NewReader("a long password 1\na long password 2\n"), &out); rc != 1 {
		t.Fatalf("differing confirmation accepted: %d", rc)
	}
	if rc := operatorCmd([]string{"init", "--user", "ops", "--out", p}, strings.NewReader("a long password 1\na long password 1\n"), &out); rc != 0 {
		t.Fatalf("rc %d", rc)
	}
	if !strings.Contains(out.String(), "otpauth://totp/") {
		t.Fatal(out.String())
	}
	op, err := fleet.LoadOperator(p)
	if err != nil || op.Username != "ops" || !strings.HasPrefix(op.Password, "pbkdf2-sha256$600000$") {
		t.Fatalf("%v %+v", err, op)
	}
	if rc := operatorCmd([]string{"init", "--user", "ops", "--out", p, "--stdin"}, strings.NewReader("another long password\n"), &out); rc != 1 {
		t.Fatal("existing operator file overwritten")
	}
}

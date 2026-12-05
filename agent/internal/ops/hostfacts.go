package ops

import (
	"bufio"
	"bytes"
	"context"
	"encoding/hex"
	"net"
	"os"
	"os/exec"
	"strconv"
	"strings"
	"time"

	"rdlultra.net/agent/internal/version"
)

// CollectHostFacts gathers what the agent cannot see from inside its container: sshd settings, the host firewall,
// NTP state and the listening TCP sockets. Run by the host CLI (`ultra audit`, root); every probe is best effort.
// Nothing here reads a secret: sshd's effective settings (sshd -T) or its config file, systemd/ufw/nft status
// output, /proc/net/tcp{,6}.
func CollectHostFacts(ctx context.Context) *HostFacts {
	f := &HostFacts{CollectedAt: time.Now().UTC().Truncate(time.Second), CLIVersion: version.Version}
	collectSSH(ctx, f)
	collectFirewall(ctx, f)
	if out, err := runQuiet(ctx, "timedatectl", "show", "-p", "NTPSynchronized", "--value"); err == nil {
		v := strings.TrimSpace(out)
		f.NTP.Known = v == "yes" || v == "no"
		f.NTP.Synchronized = v == "yes"
	}
	f.Listening = append(listening("/proc/net/tcp", false), listening("/proc/net/tcp6", true)...)
	return f
}

func runQuiet(ctx context.Context, name string, args ...string) (string, error) {
	cctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	cmd := exec.CommandContext(cctx, name, args...)
	var out bytes.Buffer
	cmd.Stdout = &out
	err := cmd.Run()
	return out.String(), err
}

func collectSSH(ctx context.Context, f *HostFacts) {
	kv := map[string]string{}
	if out, err := runQuiet(ctx, "sshd", "-T"); err == nil {
		for _, l := range strings.Split(out, "\n") {
			k, v, ok := strings.Cut(strings.TrimSpace(l), " ")
			if ok {
				kv[strings.ToLower(k)] = strings.TrimSpace(v)
			}
		}
	} else if b, err := os.ReadFile("/etc/ssh/sshd_config"); err == nil {
		// first value wins (sshd semantics); Match blocks are not evaluated
		sc := bufio.NewScanner(bytes.NewReader(b))
		for sc.Scan() {
			l := strings.TrimSpace(sc.Text())
			if l == "" || strings.HasPrefix(l, "#") {
				continue
			}
			if strings.HasPrefix(strings.ToLower(l), "match ") {
				break
			}
			fs := strings.Fields(l)
			if len(fs) >= 2 {
				if _, seen := kv[strings.ToLower(fs[0])]; !seen {
					kv[strings.ToLower(fs[0])] = fs[1]
				}
			}
		}
		if kv["permitrootlogin"] == "" {
			kv["permitrootlogin"] = "prohibit-password"
		}
		if kv["passwordauthentication"] == "" {
			kv["passwordauthentication"] = "yes"
		}
	} else {
		return
	}
	f.SSH.Present = true
	f.SSH.PermitRootLogin = clip(kv["permitrootlogin"])
	f.SSH.PasswordAuthentication = clip(kv["passwordauthentication"])
	f.SSH.Port, _ = strconv.Atoi(kv["port"])
	if f.SSH.Port == 0 {
		f.SSH.Port = 22
	}
}

func clip(s string) string {
	if len(s) > 32 {
		return s[:32]
	}
	return s
}

func collectFirewall(ctx context.Context, f *HostFacts) {
	f.Firewall.Tool = "none"
	if out, err := runQuiet(ctx, "ufw", "status"); err == nil {
		f.Firewall.Tool = "ufw"
		f.Firewall.Active = strings.Contains(strings.ToLower(out), "status: active")
		if f.Firewall.Active {
			return
		}
	}
	if out, err := runQuiet(ctx, "firewall-cmd", "--state"); err == nil {
		f.Firewall.Tool = "firewalld"
		f.Firewall.Active = strings.TrimSpace(out) == "running"
		if f.Firewall.Active {
			return
		}
	}
	if out, err := runQuiet(ctx, "nft", "list", "ruleset"); err == nil {
		// Docker's own chains do not count: an input chain with a drop policy or drop/reject rules does
		low := strings.ToLower(out)
		if strings.Contains(low, "hook input") && (strings.Contains(low, "policy drop") || strings.Contains(low, " drop") || strings.Contains(low, "reject")) {
			f.Firewall.Tool, f.Firewall.Active = "nftables", true
			return
		}
		if f.Firewall.Tool == "none" {
			f.Firewall.Tool = "nftables"
		}
	}
	if out, err := runQuiet(ctx, "iptables", "-S", "INPUT"); err == nil {
		if strings.Contains(out, "-P INPUT DROP") || strings.Contains(out, "-j DROP") || strings.Contains(out, "-j REJECT") {
			f.Firewall.Tool, f.Firewall.Active = "iptables", true
		}
	}
}

// listening parses /proc/net/tcp(6): state 0A = LISTEN; addresses are little-endian hex per 32-bit word.
func listening(path string, v6 bool) []HostSocket {
	b, err := os.ReadFile(path)
	if err != nil {
		return nil
	}
	var out []HostSocket
	for i, l := range strings.Split(string(b), "\n") {
		fs := strings.Fields(l)
		if i == 0 || len(fs) < 4 || fs[3] != "0A" {
			continue
		}
		addr, port, ok := strings.Cut(fs[1], ":")
		if !ok {
			continue
		}
		p, err := strconv.ParseUint(port, 16, 16)
		if err != nil {
			continue
		}
		raw, err := hex.DecodeString(addr)
		if err != nil || (!v6 && len(raw) != 4) || (v6 && len(raw) != 16) {
			continue
		}
		for w := 0; w+4 <= len(raw); w += 4 {
			raw[w], raw[w+1], raw[w+2], raw[w+3] = raw[w+3], raw[w+2], raw[w+1], raw[w]
		}
		ip := net.IP(raw)
		a := ip.String()
		if ip.IsUnspecified() {
			a = "0.0.0.0"
			if v6 {
				a = "::"
			}
		}
		out = append(out, HostSocket{Addr: a, Port: int(p)})
	}
	return out
}

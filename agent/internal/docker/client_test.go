package docker

import (
	"bytes"
	"encoding/binary"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func frame(stream byte, s string) []byte {
	h := make([]byte, 8)
	h[0] = stream
	binary.BigEndian.PutUint32(h[4:], uint32(len(s)))
	return append(h, s...)
}

func TestDemuxSplitsFramesIntoLines(t *testing.T) {
	var buf bytes.Buffer
	buf.Write(frame(1, "hello wo"))
	buf.Write(frame(1, "rld\nsecond\n"))
	buf.Write(frame(2, "err line\n"))
	buf.Write(frame(1, "tail without newline"))
	var got []LogLine
	if err := demux(&buf, func(l LogLine) error { got = append(got, l); return nil }); err != nil {
		t.Fatal(err)
	}
	want := []LogLine{{"stdout", "hello world"}, {"stdout", "second"}, {"stderr", "err line"}, {"stdout", "tail without newline"}}
	if len(got) != len(want) {
		t.Fatalf("%+v", got)
	}
	for i := range want {
		if got[i] != want[i] {
			t.Fatalf("line %d: %+v", i, got[i])
		}
	}
}

func TestVersionNegotiation(t *testing.T) {
	for _, c := range []struct{ daemon, min, want string }{
		{"1.53", "1.44", "1.47"}, // newer daemon: our max
		{"1.43", "1.24", "1.43"}, // older daemon within range: its version
		{"1.60", "1.50", "1.50"}, // daemon dropped our max: its minimum
	} {
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			json.NewEncoder(w).Encode(map[string]string{"ApiVersion": c.daemon, "MinAPIVersion": c.min})
		}))
		cl, _ := New("tcp://" + strings.TrimPrefix(srv.URL, "http://"))
		v, err := cl.apiVersion(t.Context())
		srv.Close()
		if err != nil || v != c.want {
			t.Errorf("daemon %s/%s → %s %v, want %s", c.daemon, c.min, v, err, c.want)
		}
	}
	if _, err := New("unix:///var/run/docker.sock"); err == nil {
		t.Fatal("direct socket access must be refused")
	}
}

func TestProxyRefusalIsTyped(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/version" {
			json.NewEncoder(w).Encode(map[string]string{"ApiVersion": "1.47"})
			return
		}
		w.WriteHeader(403)
		w.Write([]byte("<html><body><h1>403 Forbidden</h1></body></html>"))
	}))
	defer srv.Close()
	cl, _ := New(srv.URL)
	_, err := cl.ListContainers(t.Context(), true)
	if !IsForbidden(err) || !strings.Contains(err.Error(), "refused by docker-socket-proxy") {
		t.Fatalf("%v", err)
	}
}

func TestRemoveAlsoRemovesAnonymousVolumes(t *testing.T) {
	var got string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/version" {
			json.NewEncoder(w).Encode(map[string]string{"ApiVersion": "1.47"})
			return
		}
		if r.Method == http.MethodDelete {
			got = r.URL.RawQuery
		}
		w.WriteHeader(204)
	}))
	defer srv.Close()
	cl, _ := New(srv.URL)
	if err := cl.Remove(t.Context(), "rdlultra-job-x"); err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(got, "v=1") || !strings.Contains(got, "force=1") {
		t.Fatalf("DELETE query %q", got)
	}
}

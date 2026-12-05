package jobs

import (
	"context"
	"errors"
	"fmt"
	"testing"
)

func TestPhasesRecordToolSteps(t *testing.T) {
	op := &Op{Type: "tool.run", Kind: "job", Implemented: true, Phase: "O9", Run: func(ctx context.Context, jc *JobContext) (any, error) {
		ph := jc.Phases()
		if ph.Next("Bad Name") || ph.Next("") || ph.Next("x/y") {
			return nil, errors.New("invalid phase name accepted")
		}
		ph.Next("connect")
		ph.Logf("info", "connected")
		ph.Next("connect") // repeated: no new step
		ph.Next("check")
		if ph.Current() != "check" {
			return nil, fmt.Errorf("current %q", ph.Current())
		}
		ph.Close(errors.New("source check failed"))
		ph.Close(nil) // nothing open
		ph2 := jc.Phases()
		for i := 0; i < MaxPhases+5; i++ {
			ph2.Next(fmt.Sprintf("p%d", i))
		}
		ph2.Close(ErrCancelled)
		return nil, nil
	}}
	e := newEnv(t, "", op)
	j, _, err := e.eng.Submit(SubmitRequest{Type: "tool.run", Params: []byte(`{}`), RequestedBy: "user:1", Reason: "r"})
	if err != nil {
		t.Fatal(err)
	}
	j = waitTerminal(t, e.eng, j.ID)
	if j.State != Succeeded {
		t.Fatalf("%s %+v", j.State, j.Error)
	}
	if len(j.Steps) != 2+MaxPhases {
		t.Fatalf("%d steps", len(j.Steps))
	}
	if s := j.Steps[0]; s.Name != "connect" || s.Status != StepSucceeded || s.FinishedAt == nil {
		t.Fatalf("connect %+v", s)
	}
	if s := j.Steps[1]; s.Name != "check" || s.Status != StepFailed || s.Detail != "source check failed" {
		t.Fatalf("check %+v", s)
	}
	if s := j.Steps[len(j.Steps)-1]; s.Name != fmt.Sprintf("p%d", MaxPhases-1) || s.Status != StepCancelled {
		t.Fatalf("last %+v", s)
	}
	lines, _ := e.store.ReadLogs(j.ID, 0, 0)
	found := false
	for _, l := range lines {
		if l.Msg == "connected" && l.Step == "connect" {
			found = true
		}
	}
	if !found {
		t.Fatal("phase log line not tagged with its step")
	}
}

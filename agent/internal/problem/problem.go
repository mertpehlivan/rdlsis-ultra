// Package problem writes RFC 9457 problem details with a stable machine-readable "code".
package problem

import (
	"encoding/json"
	"net/http"
)

// TypeBase prefixes the problem "type" URI.
const TypeBase = "https://rdlultra.net/problems/"

// Problem is an RFC 9457 problem document. Extensions are merged into the top-level object.
type Problem struct {
	Status     int
	Code       string
	Title      string
	Detail     string
	Extensions map[string]any
}

// Error makes a Problem usable as an error.
func (p *Problem) Error() string { return p.Code + ": " + p.Detail }

// New builds a problem.
func New(status int, code, title, detail string) *Problem {
	return &Problem{Status: status, Code: code, Title: title, Detail: detail}
}

// With adds an extension member.
func (p *Problem) With(key string, value any) *Problem {
	if p.Extensions == nil {
		p.Extensions = map[string]any{}
	}
	p.Extensions[key] = value
	return p
}

// Write sends the problem as application/problem+json.
func Write(w http.ResponseWriter, p *Problem) {
	body := map[string]any{}
	for k, v := range p.Extensions {
		body[k] = v
	}
	body["type"] = TypeBase + p.Code
	body["title"] = p.Title
	body["status"] = p.Status
	body["code"] = p.Code
	if p.Detail != "" {
		body["detail"] = p.Detail
	}
	w.Header().Set("Content-Type", "application/problem+json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(p.Status)
	_ = json.NewEncoder(w).Encode(body)
}

// Common constructors.
func BadRequest(code, detail string) *Problem {
	return New(http.StatusBadRequest, code, "Bad request", detail)
}
func NotFound(detail string) *Problem {
	return New(http.StatusNotFound, "not_found", "Not found", detail)
}
func Conflict(code, detail string) *Problem {
	return New(http.StatusConflict, code, "Conflict", detail)
}
func Unprocessable(code, detail string) *Problem {
	return New(http.StatusUnprocessableEntity, code, "Unprocessable request", detail)
}
func Internal(detail string) *Problem {
	return New(http.StatusInternalServerError, "internal", "Internal error", detail)
}
func NotImplemented(op, phase string) *Problem {
	return New(http.StatusNotImplemented, "not_implemented", "Operation not implemented yet",
		op+" becomes available in phase "+phase).With("operation", op).With("phase", phase)
}
func DockerUnavailable(detail string) *Problem {
	return New(http.StatusBadGateway, "docker_unavailable", "Docker is not reachable through the socket proxy", detail)
}

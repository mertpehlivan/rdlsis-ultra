package heartbeat

import (
	"bytes"
	"encoding/json"
	"fmt"
	"math/big"
	"regexp"
	"sort"
	"strings"
)

// A deliberately small JSON Schema (draft 2020-12) validator for the subset the heartbeat schema uses: type (one
// name or a list), enum, pattern, minimum, maximum, properties, required, additionalProperties (false only) and the
// annotations $schema, $id, title, description. Any other keyword makes the schema itself invalid, so the schema
// cannot start relying on a keyword this validator would silently ignore. The API (Java) and the web tests read the
// same file with the same rules.

// Node is one parsed schema node.
type Node struct {
	Types      []string
	Enum       []string
	Pattern    *regexp.Regexp
	PatternSrc string
	Minimum    *big.Float
	Maximum    *big.Float
	Properties map[string]*Node
	Required   []string
	// Closed is additionalProperties: false.
	Closed bool
}

var annotations = map[string]bool{"$schema": true, "$id": true, "title": true, "description": true}

var knownTypes = map[string]bool{"object": true, "string": true, "integer": true, "number": true, "boolean": true, "null": true}

// ParseSchema compiles a schema document of the supported subset.
func ParseSchema(b []byte) (*Node, error) {
	var raw any
	d := json.NewDecoder(bytes.NewReader(b))
	d.UseNumber()
	if err := d.Decode(&raw); err != nil {
		return nil, fmt.Errorf("schema: %w", err)
	}
	return parseNode(raw, "$")
}

func parseNode(v any, path string) (*Node, error) {
	m, ok := v.(map[string]any)
	if !ok {
		return nil, fmt.Errorf("%s: schema node is not an object", path)
	}
	n := &Node{}
	for k, val := range m {
		switch {
		case annotations[k]:
		case k == "type":
			switch t := val.(type) {
			case string:
				n.Types = []string{t}
			case []any:
				for _, x := range t {
					s, ok := x.(string)
					if !ok {
						return nil, fmt.Errorf("%s.type: not a string", path)
					}
					n.Types = append(n.Types, s)
				}
			default:
				return nil, fmt.Errorf("%s.type: invalid", path)
			}
			for _, t := range n.Types {
				if !knownTypes[t] {
					return nil, fmt.Errorf("%s.type: unknown type %q", path, t)
				}
			}
		case k == "enum":
			list, ok := val.([]any)
			if !ok || len(list) == 0 {
				return nil, fmt.Errorf("%s.enum: not a non-empty list", path)
			}
			for _, x := range list {
				s, ok := x.(string)
				if !ok {
					return nil, fmt.Errorf("%s.enum: only string enumerations are supported", path)
				}
				n.Enum = append(n.Enum, s)
			}
		case k == "pattern":
			s, ok := val.(string)
			if !ok {
				return nil, fmt.Errorf("%s.pattern: not a string", path)
			}
			if !strings.HasPrefix(s, "^") || !strings.HasSuffix(s, "$") {
				return nil, fmt.Errorf("%s.pattern: must be anchored (^…$)", path)
			}
			re, err := regexp.Compile(s)
			if err != nil {
				return nil, fmt.Errorf("%s.pattern: %w", path, err)
			}
			n.Pattern, n.PatternSrc = re, s
		case k == "minimum" || k == "maximum":
			num, ok := val.(json.Number)
			if !ok {
				return nil, fmt.Errorf("%s.%s: not a number", path, k)
			}
			f, _, err := big.ParseFloat(num.String(), 10, 128, big.ToNearestEven)
			if err != nil {
				return nil, fmt.Errorf("%s.%s: %w", path, k, err)
			}
			if k == "minimum" {
				n.Minimum = f
			} else {
				n.Maximum = f
			}
		case k == "properties":
			pm, ok := val.(map[string]any)
			if !ok {
				return nil, fmt.Errorf("%s.properties: not an object", path)
			}
			n.Properties = map[string]*Node{}
			for name, sub := range pm {
				c, err := parseNode(sub, path+"."+name)
				if err != nil {
					return nil, err
				}
				n.Properties[name] = c
			}
		case k == "required":
			list, ok := val.([]any)
			if !ok {
				return nil, fmt.Errorf("%s.required: not a list", path)
			}
			for _, x := range list {
				s, ok := x.(string)
				if !ok {
					return nil, fmt.Errorf("%s.required: not a string", path)
				}
				n.Required = append(n.Required, s)
			}
		case k == "additionalProperties":
			if b, ok := val.(bool); !ok || b {
				return nil, fmt.Errorf("%s.additionalProperties: only false is supported", path)
			}
			n.Closed = true
		default:
			return nil, fmt.Errorf("%s: unsupported keyword %q", path, k)
		}
	}
	if len(n.Types) == 0 {
		return nil, fmt.Errorf("%s: type is required", path)
	}
	for _, r := range n.Required {
		if _, ok := n.Properties[r]; !ok {
			return nil, fmt.Errorf("%s.required: %q has no property schema", path, r)
		}
	}
	return n, nil
}

// HasType reports whether t is one of the node's types.
func (n *Node) HasType(t string) bool {
	for _, x := range n.Types {
		if x == t {
			return true
		}
	}
	return false
}

// Validate checks a JSON document against the schema. Violations name paths and rules only, never values (they
// are logged and shown in the panel; a rejected value may be exactly the personal data the schema keeps out).
func (n *Node) Validate(doc []byte) []string {
	var v any
	d := json.NewDecoder(bytes.NewReader(doc))
	d.UseNumber()
	if err := d.Decode(&v); err != nil {
		return []string{"$: not JSON"}
	}
	if d.More() {
		return []string{"$: trailing data"}
	}
	var out []string
	n.check(v, "$", &out)
	return out
}

func typeOf(v any) string {
	switch x := v.(type) {
	case nil:
		return "null"
	case bool:
		return "boolean"
	case string:
		return "string"
	case json.Number:
		if _, ok := new(big.Int).SetString(x.String(), 10); ok {
			return "integer"
		}
		return "number"
	case map[string]any:
		return "object"
	case []any:
		return "array"
	}
	return "unknown"
}

func (n *Node) check(v any, path string, out *[]string) {
	t := typeOf(v)
	ok := n.HasType(t) || (t == "integer" && n.HasType("number"))
	if !ok {
		*out = append(*out, fmt.Sprintf("%s: expected %s", path, strings.Join(n.Types, " or ")))
		return
	}
	switch x := v.(type) {
	case string:
		if len(n.Enum) > 0 {
			found := false
			for _, e := range n.Enum {
				if e == x {
					found = true
					break
				}
			}
			if !found {
				*out = append(*out, path+": not one of the allowed values")
			}
		}
		if n.Pattern != nil && !n.Pattern.MatchString(x) {
			*out = append(*out, path+": does not match the required format")
		}
	case json.Number:
		f, _, err := big.ParseFloat(x.String(), 10, 128, big.ToNearestEven)
		if err != nil {
			*out = append(*out, path+": not a number")
			return
		}
		if n.Minimum != nil && f.Cmp(n.Minimum) < 0 {
			*out = append(*out, path+": below the minimum")
		}
		if n.Maximum != nil && f.Cmp(n.Maximum) > 0 {
			*out = append(*out, path+": above the maximum")
		}
	case map[string]any:
		for _, r := range n.Required {
			if _, ok := x[r]; !ok {
				*out = append(*out, fmt.Sprintf("%s.%s: required", path, r))
			}
		}
		keys := make([]string, 0, len(x))
		for k := range x {
			keys = append(keys, k)
		}
		sort.Strings(keys)
		for _, k := range keys {
			sub, ok := n.Properties[k]
			if !ok {
				if n.Closed {
					*out = append(*out, fmt.Sprintf("%s: unexpected property %s", path, safeKey(k)))
				}
				continue
			}
			sub.check(x[k], path+"."+k, out)
		}
	}
}

var safeKeyRe = regexp.MustCompile(`^[A-Za-z][A-Za-z0-9]{0,39}$`)

// safeKey names an unexpected key only when it looks like an identifier (a key can itself carry data).
func safeKey(k string) string {
	if safeKeyRe.MatchString(k) {
		return k
	}
	return "(non-identifier key)"
}

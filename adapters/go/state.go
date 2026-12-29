package regulusadk

import (
	"fmt"
	"log"
	"math"
	"regexp"
	"strconv"
	"strings"
	"time"
)

// ADK session-state keys Regulus reads. The same names as the Java RegulusState
// and the Python adapter's state module.
const (
	PurposeCode       = "regulus.purpose_code"
	SubjectID         = "regulus.subject_id"
	TenantID          = "regulus.tenant_id"
	Region            = "regulus.region"
	IdentityExpiresAt = "regulus.identity.expires_at"
	AttributePrefix   = "regulus.attr."
	Epoch             = "1970-01-01T00:00:00Z"
)

// Matches Java's Instant.parse (ISO-8601 with seconds and an offset), keeping
// the fraction separate so nanosecond precision is not truncated.
var instantPattern = regexp.MustCompile(`(?i)^(\d{4}-\d{2}-\d{2})T(\d{2}:\d{2}:\d{2})(?:\.(\d{0,9}))?(Z|[+-]\d{2}:[0-5]\d(?::[0-5]\d)?)$`)

// Read converts the Regulus keys from an ADK session state into the CallContext
// fields of the control-plane API.
func Read(state map[string]any) map[string]any {
	if len(state) == 0 {
		return map[string]any{}
	}
	ctx := map[string]any{}
	for key, dest := range map[string]string{
		PurposeCode: "purpose_code", SubjectID: "subject_id", TenantID: "tenant_id",
		Region: "region", IdentityExpiresAt: "identity_expires_at",
	} {
		if v := scalar(state[key]); v != "" {
			if dest == "identity_expires_at" {
				v = instant(state[key])
			}
			ctx[dest] = v
		}
	}
	attributes := map[string]string{}
	for key, raw := range state {
		if !strings.HasPrefix(key, AttributePrefix) {
			continue
		}
		name := key[len(AttributePrefix):]
		if strings.TrimSpace(name) == "" {
			continue
		}
		if v := attribute(raw); v != "" {
			attributes[name] = v
		}
	}
	if len(attributes) > 0 {
		ctx["attributes"] = attributes
	}
	return ctx
}

func scalar(value any) string {
	switch v := value.(type) {
	case nil:
		return ""
	case bool:
		return strconv.FormatBool(v)
	case string:
		return strings.TrimSpace(v)
	case float64:
		return javaDouble(v)
	case float32:
		return javaDouble(float64(v))
	case int:
		return strconv.Itoa(v)
	case int8:
		return strconv.FormatInt(int64(v), 10)
	case int16:
		return strconv.FormatInt(int64(v), 10)
	case int32:
		return strconv.FormatInt(int64(v), 10)
	case int64:
		return strconv.FormatInt(v, 10)
	case uint:
		return strconv.FormatUint(uint64(v), 10)
	case uint8:
		return strconv.FormatUint(uint64(v), 10)
	case uint16:
		return strconv.FormatUint(uint64(v), 10)
	case uint32:
		return strconv.FormatUint(uint64(v), 10)
	case uint64:
		return strconv.FormatUint(v, 10)
	default:
		s := strings.TrimSpace(fmt.Sprint(v))
		if s == "<nil>" {
			return ""
		}
		return s
	}
}

func attribute(value any) string {
	switch value.(type) {
	case nil, bool, string, float64, float32,
		int, int8, int16, int32, int64, uint, uint8, uint16, uint32, uint64:
		return scalar(value)
	default:
		log.Printf("Dropping non-scalar policy attribute of type %T", value)
		return ""
	}
}

// javaDouble formats a float the way Java 21's Double.toString does: NaN,
// Infinity, capital E with no '+' or leading zeros, at least one decimal digit,
// and plain notation inside 1e-3 <= |x| < 1e7.
func javaDouble(f float64) string {
	if math.IsNaN(f) {
		return "NaN"
	}
	if math.IsInf(f, 1) {
		return "Infinity"
	}
	if math.IsInf(f, -1) {
		return "-Infinity"
	}
	if f == 0 {
		if math.Signbit(f) {
			return "-0.0"
		}
		return "0.0"
	}
	sign := ""
	if f < 0 {
		sign = "-"
	}
	s := strconv.FormatFloat(math.Abs(f), 'e', -1, 64)
	e := strings.IndexByte(s, 'e')
	mant, expStr := s[:e], s[e+1:]
	exp, _ := strconv.Atoi(expStr)
	digits := strings.ReplaceAll(mant, ".", "")
	plain := math.Abs(f) >= 1e-3 && math.Abs(f) < 1e7
	if plain {
		point := exp + 1
		switch {
		case point <= 0:
			return sign + "0." + strings.Repeat("0", -point) + digits
		case point >= len(digits):
			return sign + digits + strings.Repeat("0", point-len(digits)) + ".0"
		default:
			return sign + digits[:point] + "." + digits[point:]
		}
	}
	if !strings.Contains(mant, ".") {
		mant += ".0"
	}
	return sign + mant + "E" + strconv.Itoa(exp)
}

// instant converts an expiry to UTC in Java's Instant.toString spelling.
// An unparseable or ambiguous value becomes Epoch so the call fails closed.
func instant(value any) string {
	switch v := value.(type) {
	case time.Time:
		if _, offset := v.Zone(); offset == 0 && v.Location() == time.UTC {
			return formatInstant(v)
		}
		if v.Location() == nil {
			return Epoch
		}
		// time.Time always carries a location; a zero-offset fixed zone is
		// indistinguishable from UTC for Instant.parse.
		return formatInstant(v.UTC())
	case string:
		s := strings.TrimSpace(v)
		if s == "" {
			return Epoch
		}
		m := instantPattern.FindStringSubmatch(s)
		if m == nil {
			return Epoch
		}
		date, clock, fraction, zone := m[1], m[2], m[3], strings.ToUpper(m[4])
		nextDay := clock == "24:00:00" && strings.Trim(fraction, "0") == ""
		if nextDay {
			clock = "00:00:00"
		} else if clock == "23:59:60" {
			clock = "23:59:59"
		}
		offset, err := parseZoneOffset(zone)
		if err != nil {
			return Epoch
		}
		parsed, err := time.Parse("2006-01-02T15:04:05", date+"T"+clock)
		if err != nil {
			return Epoch
		}
		if nextDay {
			parsed = parsed.AddDate(0, 0, 1)
		}
		return formatInstantFraction(parsed.Add(-time.Duration(offset)*time.Second), fraction)
	default:
		return Epoch
	}
}

// parseZoneOffset returns the offset in seconds for "Z" or ±HH:MM[:SS].
func parseZoneOffset(zone string) (int, error) {
	if zone == "Z" {
		return 0, nil
	}
	sign := 1
	if zone[0] == '-' {
		sign = -1
	}
	parts := strings.Split(zone[1:], ":")
	if len(parts) < 2 || len(parts) > 3 {
		return 0, fmt.Errorf("invalid offset %q", zone)
	}
	hours, err := strconv.Atoi(parts[0])
	if err != nil {
		return 0, err
	}
	minutes, err := strconv.Atoi(parts[1])
	if err != nil || minutes > 59 {
		return 0, fmt.Errorf("invalid offset %q", zone)
	}
	seconds := 0
	if len(parts) == 3 {
		seconds, err = strconv.Atoi(parts[2])
		if err != nil || seconds > 59 {
			return 0, fmt.Errorf("invalid offset %q", zone)
		}
	}
	total := sign * (hours*3600 + minutes*60 + seconds)
	if total > 18*3600 || total < -18*3600 {
		return 0, fmt.Errorf("offset out of ZoneOffset range %q", zone)
	}
	return total, nil
}

func formatInstant(t time.Time) string {
	return formatInstantFraction(t, fmt.Sprintf("%09d", t.Nanosecond()))
}

func formatInstantFraction(t time.Time, fraction string) string {
	fraction = strings.TrimRight(fraction, "0")
	for len(fraction) > 0 && len(fraction)%3 != 0 {
		fraction += "0"
	}
	stamp := t.Format("2006-01-02T15:04:05")
	if fraction == "" {
		return stamp + "Z"
	}
	return stamp + "." + fraction + "Z"
}

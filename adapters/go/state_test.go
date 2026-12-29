package regulusadk

import (
	"encoding/csv"
	"math"
	"os"
	"reflect"
	"strconv"
	"testing"
	"time"
)

// These fixtures are shared with the Python adapter so both adapters send the
// same CallContext spellings for scalars, floats and identity expiries.
func readFixture(t *testing.T, name string) [][]string {
	t.Helper()
	f, err := os.Open("../python/tests/" + name)
	if err != nil {
		t.Fatalf("open fixture %s: %v", name, err)
	}
	defer f.Close()
	rows, err := csv.NewReader(f).ReadAll()
	if err != nil {
		t.Fatalf("read fixture %s: %v", name, err)
	}
	return rows[1:]
}

func TestStateScalarsMatchPython(t *testing.T) {
	for _, row := range readFixture(t, "state-scalars.csv") {
		typ, value, expected := row[0], row[1], row[2]
		t.Run(typ+"/"+value, func(t *testing.T) {
			var v any
			switch typ {
			case "bool":
				v = value == "true"
			case "int":
				n, err := strconv.Atoi(value)
				if err != nil {
					t.Fatal(err)
				}
				v = n
			case "float":
				f, err := strconv.ParseFloat(value, 64)
				if err != nil {
					t.Fatal(err)
				}
				v = f
			default:
				t.Fatalf("unknown type %q", typ)
			}
			if got := scalar(v); got != expected {
				t.Errorf("scalar(%v) = %q, want %q", v, got, expected)
			}
		})
	}
}

func TestIdentityExpiriesMatchPython(t *testing.T) {
	for _, row := range readFixture(t, "identity-expiries.csv") {
		value, expected := row[0], row[1]
		t.Run(value, func(t *testing.T) {
			if got := instant(value); got != expected {
				t.Errorf("instant(%q) = %q, want %q", value, got, expected)
			}
		})
	}
}

func TestIdentityExpiryTimeValue(t *testing.T) {
	utc := time.Date(2030, 1, 1, 0, 0, 0, 123456789, time.UTC)
	if got := instant(utc); got != "2030-01-01T00:00:00.123456789Z" {
		t.Errorf("instant(time.Time) = %q", got)
	}
	offset := time.FixedZone("IST", 5*3600+30*60)
	zoned := time.Date(2030, 1, 1, 5, 30, 0, 0, offset)
	if got := instant(zoned); got != "2030-01-01T00:00:00Z" {
		t.Errorf("instant(zoned) = %q", got)
	}
}

func TestReadState(t *testing.T) {
	got := Read(map[string]any{
		PurposeCode:                             " account-servicing ",
		SubjectID:                               "u1",
		TenantID:                                "acme",
		Region:                                  "europe-west2",
		IdentityExpiresAt:                       "not-a-date",
		AttributePrefix + "vulnerable_customer": false,
		AttributePrefix + "score":               1.5,
		AttributePrefix + "dropped":             map[string]any{"a": 1},
		AttributePrefix + " ":                   "ignored",
		"unrelated":                             "ignored",
	})
	want := map[string]any{
		"purpose_code":        "account-servicing",
		"subject_id":          "u1",
		"tenant_id":           "acme",
		"region":              "europe-west2",
		"identity_expires_at": Epoch,
		"attributes":          map[string]string{"vulnerable_customer": "false", "score": "1.5"},
	}
	if len(got) != len(want) {
		t.Fatalf("Read = %#v, want %#v", got, want)
	}
	for k, v := range want {
		if !reflect.DeepEqual(got[k], v) {
			t.Errorf("Read[%q] = %#v, want %#v", k, got[k], v)
		}
	}
	if got := Read(nil); len(got) != 0 {
		t.Errorf("Read(nil) = %#v, want empty", got)
	}
	if got := javaDouble(math.NaN()); got != "NaN" {
		t.Errorf("javaDouble(NaN) = %q", got)
	}
}

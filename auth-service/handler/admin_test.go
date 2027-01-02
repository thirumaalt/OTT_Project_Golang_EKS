package handler

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/gin-gonic/gin"
	"github.com/golang-jwt/jwt/v5"
)

func adminLogin(t *testing.T, body string) *httptest.ResponseRecorder {
	t.Helper()
	return loginAs(t, "right-password", body)
}

func loginAs(t *testing.T, adminPassword, body string) *httptest.ResponseRecorder {
	t.Helper()
	gin.SetMode(gin.TestMode)
	r := gin.New()
	RegisterAdmin(r, "boss", adminPassword, "test-secret")
	w := httptest.NewRecorder()
	r.ServeHTTP(w, httptest.NewRequest(http.MethodPost, "/api/admin/login", strings.NewReader(body)))
	return w
}

func TestAdminLoginToken(t *testing.T) {
	w := adminLogin(t, `{"username":"boss","password":"right-password"}`)
	if w.Code != http.StatusOK {
		t.Fatalf("status %d: %s", w.Code, w.Body)
	}
	var res struct{ Token string }
	if err := json.Unmarshal(w.Body.Bytes(), &res); err != nil {
		t.Fatal(err)
	}
	claims := jwt.MapClaims{}
	if _, err := jwt.ParseWithClaims(res.Token, claims, func(*jwt.Token) (any, error) { return []byte("test-secret"), nil }); err != nil {
		t.Fatal(err)
	}
	if claims["role"] != "admin" || claims["userId"] != nil || claims["exp"] == nil {
		t.Fatalf("unexpected claims: %v", claims)
	}
}

func TestAdminLoginRefused(t *testing.T) {
	tests := map[string]struct {
		body   string
		status int
	}{
		"wrong password": {`{"username":"boss","password":"wrong"}`, http.StatusUnauthorized},
		"wrong username": {`{"username":"someone","password":"right-password"}`, http.StatusUnauthorized},
		"no password":    {`{"username":"boss"}`, http.StatusBadRequest},
	}
	for name, tt := range tests {
		t.Run(name, func(t *testing.T) {
			if w := adminLogin(t, tt.body); w.Code != tt.status {
				t.Fatalf("status %d, want %d", w.Code, tt.status)
			}
		})
	}
}

func TestAdminLoginIsOffWithoutPassword(t *testing.T) {
	if w := loginAs(t, "", `{"username":"boss","password":""}`); w.Code != http.StatusNotFound {
		t.Fatalf("status %d, want 404", w.Code)
	}
}

func TestNewAdminNeedsUsernameAndPassword(t *testing.T) {
	for _, login := range [][2]string{{"", "password"}, {"boss", ""}, {"boss", strings.Repeat("x", 73)}} {
		if _, err := NewAdmin(login[0], login[1], "test-secret"); err == nil {
			t.Errorf("no error for username %q and a %d-byte password", login[0], len(login[1]))
		}
	}
}

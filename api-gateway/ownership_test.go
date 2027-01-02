package main

import (
	"net/http"
	"net/http/httptest"
	"testing"

	"github.com/gin-gonic/gin"
	"github.com/golang-jwt/jwt/v5"
	"github.com/myflix/api-gateway/proxy"
)

// newGateway runs the real middleware in front of a fake service that answers
// with the user id, path and query it received.
func newGateway(t *testing.T) http.Handler {
	t.Helper()
	gin.SetMode(gin.TestMode)
	jwtSecret = []byte("test-secret")
	service := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write([]byte(r.Header.Get(userIDHeader) + " " + r.URL.EscapedPath() + " " + r.URL.RawQuery))
	}))
	t.Cleanup(service.Close)

	r := gin.New()
	r.Use(dropClientUserID())
	r.Any("/api/auth/*path", proxy.To(service.URL+"/api/auth"))
	protected := r.Group("/", authMiddleware(), ownDataOnly())
	for _, name := range []string{"watchhistory", "analytics", "subscription", "user"} {
		protected.Any("/api/"+name+"/*path", proxy.To(service.URL+"/"+name))
	}
	return r
}

func tokenFor(t *testing.T, claims jwt.MapClaims) string {
	t.Helper()
	s, err := jwt.NewWithClaims(jwt.SigningMethodHS512, claims).SignedString([]byte("test-secret"))
	if err != nil {
		t.Fatal(err)
	}
	return s
}

func TestOwnDataOnly(t *testing.T) {
	gateway := newGateway(t)
	user7 := tokenFor(t, jwt.MapClaims{"userId": 7})

	tests := []struct {
		name, token, target string
		status              int
		body                string
	}{
		{"own id", user7, "/api/watchhistory/user?userId=7", 200, "7 /watchhistory/user userId=7"},
		{"no id, client header replaced", user7, "/api/user/trending", 200, "7 /user/trending "},
		{"public route, client header dropped", "", "/api/auth/login", 200, " /api/auth/login "},
		{"own subscription", user7, "/api/subscription/user/7", 200, "7 /subscription/user/7 "},
		{"encoded ? stays in the path", user7, "/api/watchhistory/user%3FuserId=8", 200, "7 /watchhistory/user%3FuserId=8 "},
		{"another id", user7, "/api/watchhistory/user?userId=8", 403, ""},
		{"own id, then another", user7, "/api/watchhistory/user?userId=7&userId=8", 403, ""},
		{"not a number", user7, "/api/watchhistory/user?userId=abc", 403, ""},
		{"another subscription", user7, "/api/subscription/user/8", 403, ""},
		{"another subscription, trailing slash", user7, "/api/subscription/user/8/", 403, ""},
		{"everyone's history", user7, "/api/watchhistory/all", 403, ""},
		{"everyone's history, trailing slash", user7, "/api/watchhistory/all/", 403, ""},
		{"everyone's analytics", user7, "/api/analytics/all", 403, ""},
		{"token without userId", tokenFor(t, jwt.MapClaims{"sub": "a"}), "/api/user/trending", 401, ""},
		{"no token", "", "/api/user/trending", 401, ""},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			req := httptest.NewRequest(http.MethodGet, tt.target, nil)
			req.Header.Set("X-User-Id", "8")
			if tt.token != "" {
				req.Header.Set("Authorization", "Bearer "+tt.token)
			}
			w := httptest.NewRecorder()
			gateway.ServeHTTP(w, req)
			if w.Code != tt.status {
				t.Fatalf("status %d, want %d: %s", w.Code, tt.status, w.Body)
			}
			if tt.body != "" && w.Body.String() != tt.body {
				t.Fatalf("service saw %q, want %q", w.Body, tt.body)
			}
		})
	}
}

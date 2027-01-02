package main

import (
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/gin-gonic/gin"
	"github.com/golang-jwt/jwt/v5"
)

// newRoutes runs the real routes in front of one fake service that answers with
// the method, path and body it received.
func newRoutes(t *testing.T) http.Handler {
	t.Helper()
	gin.SetMode(gin.TestMode)
	jwtSecret = []byte("test-secret")
	service := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		_, _ = w.Write([]byte(r.Method + " " + r.URL.Path + " " + string(body)))
	}))
	t.Cleanup(service.Close)
	for _, name := range []string{"AUTH", "MEDIA", "TRANSCODING", "METADATA", "SEARCH", "RECOMMENDATION", "USER",
		"INTERACTION", "PAYMENT", "SUBSCRIPTION", "ANALYTICS", "WATCHHISTORY"} {
		t.Setenv(name+"_BASE_URL", service.URL)
	}
	r := gin.New()
	r.Use(dropClientUserID())
	registerRoutes(r)
	return r
}

func TestRoutes(t *testing.T) {
	gateway := newRoutes(t)
	viewer := tokenFor(t, jwt.MapClaims{"userId": 7, "sub": "a"})
	admin := tokenFor(t, jwt.MapClaims{"role": "admin", "sub": "boss"})

	tests := []struct {
		name, token, request string
		viaCloudflare        bool
		status               int
		body                 string
	}{
		{"viewer browses", viewer, "GET /api/media/library", true, 200, "GET /api/media/library x"},
		{"viewer reads details", viewer, "GET /api/metadata/title/Up", true, 200, "GET /api/metadata/title/Up x"},
		{"viewer searches", viewer, "GET /api/search/semantic", true, 200, "GET /api/search/semantic x"},
		{"viewer gets recommendations", viewer, "GET /api/recommendation/home", true, 200, "GET /api/recommendation/home x"},
		{"viewer saves progress", viewer, "POST /api/user/history", true, 200, "POST /api/user/history x"},
		{"anyone logs in", "", "POST /api/auth/login", true, 200, "POST /api/auth/login x"},

		{"viewer uploads", viewer, "POST /api/cms/upload", false, 403, ""},
		{"viewer uploads, old address", viewer, "POST /api/media/upload", false, 404, ""},
		{"viewer deletes a video", viewer, "DELETE /api/cms/content?path=a", false, 403, ""},
		{"viewer deletes a video, service path", viewer, "DELETE /api/media/library?path=a", false, 404, ""},
		{"viewer saves details", viewer, "PUT /api/cms/details?title=Up", false, 403, ""},
		{"viewer transcodes", viewer, "POST /api/transcoding/transcode", false, 403, ""},
		{"viewer reads the queue", viewer, "GET /api/transcoding/status", false, 403, ""},
		{"viewer edits a title", viewer, "PUT /api/metadata/5", false, 403, ""},
		{"viewer deletes a title", viewer, "DELETE /api/metadata/5", false, 403, ""},
		{"viewer adds titles", viewer, "POST /api/metadata/bulk", false, 403, ""},
		{"viewer reindexes", viewer, "POST /api/search/reindex", false, 403, ""},
		{"no login", "", "POST /api/cms/upload", false, 401, ""},

		{"admin logs in", "", "POST /api/admin/login", false, 200, "POST /api/admin/login x"},
		{"admin uploads", admin, "POST /api/cms/upload", false, 200, "POST /api/media/upload x"},
		{"admin transcodes", admin, "POST /api/transcoding/transcode", false, 200, "POST /transcode x"},
		{"admin edits a title", admin, "PUT /api/metadata/5", false, 200, "PUT /api/metadata/5 x"},
		{"admin lists files", admin, "GET /api/cms/content", false, 200, "GET /api/media/library x"},
		{"admin deletes a video", admin, "DELETE /api/cms/content?path=a", false, 200, "DELETE /api/media/library x"},
		{"admin reads details", admin, "GET /api/cms/details?title=Up", false, 200, "GET /api/metadata/details x"},
		{"admin saves details", admin, "PUT /api/cms/details?title=Up", false, 200, "PUT /api/metadata/details x"},
		{"admin searches TMDB", admin, "GET /api/cms/matches?query=Up", false, 200, "GET /api/metadata/matches x"},
		{"admin chooses a match", admin, "PUT /api/cms/match?title=Up", false, 200, "PUT /api/metadata/match x"},
		{"viewer chooses a match", viewer, "PUT /api/cms/match?title=Up", false, 403, ""},
		{"admin picks a poster", admin, "GET /api/cms/posters?title=Up", false, 200, "GET /api/metadata/posters x"},
		{"admin is not a viewer", admin, "GET /api/user/profiles", false, 401, ""},

		{"admin login from outside", "", "POST /api/admin/login", true, 403, ""},
		{"admin token from outside", admin, "POST /api/cms/upload", true, 403, ""},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			method, target, _ := strings.Cut(tt.request, " ")
			req := httptest.NewRequest(method, target, strings.NewReader("x"))
			req.Header.Set("Authorization", "Bearer "+tt.token)
			if tt.viaCloudflare {
				req.Header.Set("Cf-Ray", "1")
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

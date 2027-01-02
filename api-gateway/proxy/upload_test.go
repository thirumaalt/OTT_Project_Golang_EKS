package proxy

import (
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/gin-gonic/gin"
)

// The service must get the first bytes while the browser is still sending the rest,
// which proves that the gateway doesn't collect the whole video in memory.
func TestUploadIsPassedOnAsItArrives(t *testing.T) {
	gin.SetMode(gin.TestMode)
	firstBytes := make(chan string, 1)
	service := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := make([]byte, 5)
		_, _ = io.ReadFull(r.Body, start)
		firstBytes <- string(start)
		rest, _ := io.ReadAll(r.Body)
		_, _ = w.Write(rest)
	}))
	defer service.Close()

	r := gin.New()
	r.POST("/upload", Upload(service.URL))
	gateway := httptest.NewServer(r)
	defer gateway.Close()

	body, browser := io.Pipe()
	go func() {
		_, _ = browser.Write([]byte("first"))
		if got := <-firstBytes; got != "first" {
			t.Errorf("service got %q", got)
		}
		_, _ = browser.Write([]byte(" second"))
		_ = browser.Close()
	}()

	resp, err := http.Post(gateway.URL+"/upload", "video/mp4", body)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if got, _ := io.ReadAll(resp.Body); string(got) != " second" {
		t.Fatalf("got %q", got)
	}
}

func TestOtherRequestsReachTheService(t *testing.T) {
	gin.SetMode(gin.TestMode)
	service := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		_, _ = w.Write([]byte(r.URL.RequestURI() + " " + string(body)))
	}))

	r := gin.New()
	r.POST("/api/*path", To(service.URL))
	send := func() *httptest.ResponseRecorder {
		w := httptest.NewRecorder()
		r.ServeHTTP(w, httptest.NewRequest(http.MethodPost, "/api/a?b=1", strings.NewReader("hello")))
		return w
	}
	if w := send(); w.Body.String() != "/a?b=1 hello" {
		t.Fatalf("service saw %q", w.Body)
	}
	service.Close()
	if w := send(); w.Code != http.StatusBadGateway {
		t.Fatalf("status %d with the service down, want 502", w.Code)
	}
}

func TestVideoIsStreamed(t *testing.T) {
	gin.SetMode(gin.TestMode)
	service := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Range", "bytes 0-4/5")
		w.WriteHeader(http.StatusPartialContent)
		_, _ = w.Write([]byte(r.Header.Get("Range")))
	}))
	defer service.Close()

	r := gin.New()
	r.GET("/media/*path", MediaProxy(service.URL))
	req := httptest.NewRequest(http.MethodGet, "/media/stream?path=a.mp4", nil)
	req.Header.Set("Range", "bytes=0-4")
	w := httptest.NewRecorder()
	r.ServeHTTP(w, req)
	if w.Code != http.StatusPartialContent || w.Body.String() != "bytes=0-4" || w.Header().Get("Content-Range") != "bytes 0-4/5" {
		t.Fatalf("got %d %q %v", w.Code, w.Body, w.Header())
	}
}

package handler

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"net/url"
	"slices"
	"strings"
	"testing"

	"github.com/gin-gonic/gin"
	"github.com/myflix/media-library-service/localstore"
	"github.com/myflix/media-library-service/s3store"
	"github.com/myflix/media-library-service/scanner"
)

const upKey = "Movies/Up.2009.mp4"

var allFiles = []string{
	"Movies/Up.2009.mkv",
	upKey,
	"hls/Movies_Up.2009.mp4/master.m3u8",
	"hls/Movies_Up_2009_mkv/master.m3u8",
	"hls/Movies_Up_2009_mp4/480p/segment_000.ts",
	"hls/Movies_Up_2009_mp4/master.m3u8",
}

// fixedFolders is a store whose folders can't be deleted.
type fixedFolders struct{ s3store.Store }

func (fixedFolders) DeleteFolder(context.Context, string) error { return errors.New("read-only") }

func mediaFolder(t *testing.T) s3store.Store {
	t.Helper()
	store, err := localstore.New(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	for _, key := range allFiles {
		if err := store.PutObject(context.Background(), key, strings.NewReader("x"), ""); err != nil {
			t.Fatal(err)
		}
	}
	return store
}

func files(t *testing.T, store s3store.Store) []string {
	t.Helper()
	objects, err := store.ListObjects(context.Background(), "")
	if err != nil {
		t.Fatal(err)
	}
	keys := []string{}
	for _, obj := range objects {
		keys = append(keys, obj.Key)
	}
	slices.Sort(keys)
	return keys
}

// callDelete sends the request to the real handler. It returns the status and the
// paths that user-service was asked to forget.
func callDelete(t *testing.T, store s3store.Store, key string, userServiceStatus int) (int, []string) {
	t.Helper()
	var forgotten []string
	users := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		forgotten = append(forgotten, r.Method+" "+r.URL.Path+" "+r.URL.Query().Get("path"))
		w.WriteHeader(userServiceStatus)
	}))
	defer users.Close()

	gin.SetMode(gin.TestMode)
	r := gin.New()
	r.DELETE("/library", New(scanner.New(store), store, users.URL).Delete)
	w := httptest.NewRecorder()
	r.ServeHTTP(w, httptest.NewRequest(http.MethodDelete, "/library?path="+url.QueryEscape(key), nil))
	return w.Code, forgotten
}

func TestDeleteRemovesTheVideoAndNothingElse(t *testing.T) {
	store := mediaFolder(t)
	status, forgotten := callDelete(t, store, upKey, http.StatusNoContent)
	if status != http.StatusNoContent {
		t.Fatalf("status %d", status)
	}
	if want := []string{"DELETE /api/user/media " + upKey}; !slices.Equal(forgotten, want) {
		t.Errorf("user-service got %v, want %v", forgotten, want)
	}
	want := []string{"Movies/Up.2009.mkv", "hls/Movies_Up_2009_mkv/master.m3u8"}
	if got := files(t, store); !slices.Equal(got, want) {
		t.Errorf("left %v, want %v", got, want)
	}
}

func TestDeleteRefusesWhatIsNotAVideo(t *testing.T) {
	for _, key := range []string{
		"", ".", "Movies", "Movies/Gone.mp4", "/" + upKey, "Movies/../" + upKey, "../x.mp4",
		"hls/Movies_Up_2009_mp4/master.m3u8", "hls/Movies_Up.2009.mp4",
	} {
		t.Run(key, func(t *testing.T) {
			store := mediaFolder(t)
			status, forgotten := callDelete(t, store, key, http.StatusNoContent)
			if status != http.StatusNotFound || forgotten != nil {
				t.Errorf("status %d, user-service got %v", status, forgotten)
			}
			if got := files(t, store); !slices.Equal(got, allFiles) {
				t.Errorf("left %v", got)
			}
		})
	}
}

func TestDeleteKeepsTheVideoWhenAStepFails(t *testing.T) {
	t.Run("user-service", func(t *testing.T) {
		store := mediaFolder(t)
		status, _ := callDelete(t, store, upKey, http.StatusInternalServerError)
		if got := files(t, store); status != http.StatusInternalServerError || !slices.Equal(got, allFiles) {
			t.Errorf("status %d, left %v", status, got)
		}
	})
	t.Run("transcoded files", func(t *testing.T) {
		store := fixedFolders{mediaFolder(t)}
		status, _ := callDelete(t, store, upKey, http.StatusNoContent)
		if got := files(t, store); status != http.StatusInternalServerError || !slices.Equal(got, allFiles) {
			t.Errorf("status %d, left %v", status, got)
		}
	})
	t.Run("user-service is down", func(t *testing.T) {
		store := mediaFolder(t)
		h := New(scanner.New(store), store, "http://127.0.0.1:1")
		if err := h.deleteAll(context.Background(), upKey); err == nil {
			t.Error("no error")
		}
	})
}

func TestDefaultUserService(t *testing.T) {
	if got := New(nil, nil, "").userServiceURL; got != "http://user-service:8085" {
		t.Error(got)
	}
}

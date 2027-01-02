package handler

import (
	"bytes"
	"mime/multipart"
	"net/http"
	"net/http/httptest"
	"slices"
	"testing"

	"github.com/gin-gonic/gin"
	"github.com/myflix/media-library-service/s3store"
	"github.com/myflix/media-library-service/scanner"
)

func callUpload(t *testing.T, store s3store.Store, filename string) int {
	t.Helper()
	var body bytes.Buffer
	form := multipart.NewWriter(&body)
	file, err := form.CreateFormFile("file", filename)
	if err != nil {
		t.Fatal(err)
	}
	_, _ = file.Write([]byte("new"))
	_ = form.Close()

	gin.SetMode(gin.TestMode)
	r := gin.New()
	r.POST("/upload", New(scanner.New(store), store, "").Upload)
	req := httptest.NewRequest(http.MethodPost, "/upload", &body)
	req.Header.Set("Content-Type", form.FormDataContentType())
	w := httptest.NewRecorder()
	r.ServeHTTP(w, req)
	return w.Code
}

func TestUploadOverAnOldVideoDropsItsTranscodedFiles(t *testing.T) {
	store := mediaFolder(t)
	if status := callUpload(t, store, "Up.2009.mp4"); status != http.StatusOK {
		t.Fatalf("status %d", status)
	}
	want := []string{"Movies/Up.2009.mkv", upKey, "hls/Movies_Up_2009_mkv/master.m3u8"}
	if got := files(t, store); !slices.Equal(got, want) {
		t.Errorf("left %v, want %v", got, want)
	}
}

func TestUploadStopsWhenTheOldTranscodedFilesStay(t *testing.T) {
	store := fixedFolders{mediaFolder(t)}
	if status := callUpload(t, store, "New.mp4"); status != http.StatusInternalServerError {
		t.Fatalf("status %d", status)
	}
	if got := files(t, store); !slices.Equal(got, allFiles) {
		t.Errorf("left %v", got)
	}
}

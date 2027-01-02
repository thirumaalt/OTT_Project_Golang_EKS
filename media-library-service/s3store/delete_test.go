package s3store

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"slices"
	"testing"
)

// fakeS3 lists two files for any prefix and records what it is asked. Every delete
// gets the given status.
func fakeS3(t *testing.T, deleteStatus int) (*Client, *[]string) {
	t.Helper()
	calls := &[]string{}
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method == http.MethodDelete {
			*calls = append(*calls, "delete "+r.URL.Path)
			w.WriteHeader(deleteStatus)
			return
		}
		prefix := r.URL.Query().Get("prefix")
		*calls = append(*calls, "list "+prefix)
		fmt.Fprintf(w, `<ListBucketResult><Contents><Key>%[1]sa.ts</Key></Contents><Contents><Key>%[1]sb.ts</Key></Contents></ListBucketResult>`, prefix)
	}))
	t.Cleanup(srv.Close)
	t.Setenv("AWS_ENDPOINT_URL", srv.URL)
	t.Setenv("AWS_ACCESS_KEY_ID", "test")
	t.Setenv("AWS_SECRET_ACCESS_KEY", "test")
	t.Setenv("AWS_MAX_ATTEMPTS", "1")
	c, err := New(context.Background(), "bucket", "ap-south-1")
	if err != nil {
		t.Fatal(err)
	}
	return c, calls
}

func TestDeleteFolder(t *testing.T) {
	c, calls := fakeS3(t, http.StatusNoContent)
	if err := c.DeleteFolder(context.Background(), "hls/Up"); err != nil {
		t.Fatal(err)
	}
	if len(*calls) != 3 || (*calls)[0] != "list hls/Up/" {
		t.Fatalf("calls %v", *calls)
	}
	for _, name := range []string{"a.ts", "b.ts"} {
		if !slices.ContainsFunc(*calls, func(call string) bool { return call == "delete /hls/Up/"+name || call == "delete /bucket/hls/Up/"+name }) {
			t.Errorf("%s not deleted: %v", name, *calls)
		}
	}
}

func TestDeleteFolderReportsAFailure(t *testing.T) {
	c, _ := fakeS3(t, http.StatusForbidden)
	if err := c.DeleteFolder(context.Background(), "hls/Up"); err == nil {
		t.Fatal("no error")
	}
}

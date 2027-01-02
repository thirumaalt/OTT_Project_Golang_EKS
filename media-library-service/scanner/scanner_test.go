package scanner

import (
	"context"
	"strings"
	"testing"

	"github.com/myflix/media-library-service/localstore"
)

func TestScanShowsWhatIsTranscoded(t *testing.T) {
	ctx := context.Background()
	store, err := localstore.New(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	want := map[string]bool{"Movies/Up.mp4": true, "Movies/Heat.mp4": false}
	for _, key := range []string{"Movies/Up.mp4", "Movies/Heat.mp4", "hls/Movies_Up_mp4/master.m3u8"} {
		if err := store.PutObject(ctx, key, strings.NewReader("x"), ""); err != nil {
			t.Fatal(err)
		}
	}
	items, err := New(store).ScanAll(ctx)
	if err != nil || len(items) != len(want) {
		t.Fatalf("%v %v", items, err)
	}
	for _, item := range items {
		if item.Transcoded != want[item.Path] {
			t.Errorf("%s: transcoded %v", item.Path, item.Transcoded)
		}
	}
}

func TestIsVideo(t *testing.T) {
	for key, want := range map[string]bool{"Movies/Up.MP4": true, "Movies/up.srt": false, "hls/x.mp4": false} {
		if IsVideo(key) != want {
			t.Errorf("IsVideo(%q) is %v", key, !want)
		}
	}
}

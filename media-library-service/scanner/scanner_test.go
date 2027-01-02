package scanner

import (
	"context"
	"strings"
	"testing"

	"github.com/myflix/media-library-service/localstore"
)

func TestScanFindsTheTranscodedVersion(t *testing.T) {
	ctx := context.Background()
	store, err := localstore.New(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	want := map[string]string{
		"Movies/Up (2009).mp4": "/api/media/hls/Movies_Up (2009)_mp4/master.m3u8", // local disk
		"Movies/Heat.mp4":      "/api/media/hls/Movies_Heat.mp4/master.m3u8",      // S3
		"Movies/Alien.mp4":     "",                                                // still transcoding
	}
	files := []string{"hls/Movies_Up (2009)_mp4/master.m3u8", "hls/Movies_Heat.mp4/master.m3u8", "hls/Movies_Alien_mp4/1080p/segment_000.ts"}
	for key := range want {
		files = append(files, key)
	}
	for _, key := range files {
		if err := store.PutObject(ctx, key, strings.NewReader("x"), ""); err != nil {
			t.Fatal(err)
		}
	}
	items, err := New(store).ScanAll(ctx)
	if err != nil || len(items) != len(want) {
		t.Fatalf("%v %v", items, err)
	}
	for _, item := range items {
		got := ""
		if item.HLSUrl != nil {
			got = *item.HLSUrl
		}
		if got != want[item.Path] || item.Transcoded != (got != "") {
			t.Errorf("%s: got %q and transcoded %v, want %q", item.Path, got, item.Transcoded, want[item.Path])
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

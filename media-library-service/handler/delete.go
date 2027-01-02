package handler

import (
	"context"
	"fmt"
	"log"
	"net/http"
	"net/url"
	"path"
	"time"

	"github.com/gin-gonic/gin"
	"github.com/myflix/media-library-service/scanner"
)

var userServiceClient = &http.Client{Timeout: 10 * time.Second}

// Delete removes a video, its transcoded files, and its entries in everyone's
// history and My List. The video goes last: when an earlier step fails it is still
// listed, so the admin can try again.
//
// DELETE /api/media/library?path=Movies/Up.mp4
func (h *Handler) Delete(c *gin.Context) {
	ctx := c.Request.Context()
	key := c.Query("path")
	if key != path.Clean(key) || path.IsAbs(key) || !scanner.IsVideo(key) || !h.store.Exists(ctx, key) {
		c.JSON(http.StatusNotFound, gin.H{"error": "video not found"})
		return
	}

	if err := h.deleteAll(ctx, key); err != nil {
		log.Printf("Delete failed for key %q: %v", key, err)
		c.JSON(http.StatusInternalServerError, gin.H{"error": "the video could not be deleted completely, please try again"})
		return
	}
	log.Printf("Deleted %q and its transcoded files", key)
	c.Status(http.StatusNoContent)
}

func (h *Handler) deleteAll(ctx context.Context, key string) error {
	if err := h.forgetMedia(ctx, key); err != nil {
		return err
	}
	if err := h.deleteTranscoded(ctx, key); err != nil {
		return err
	}
	return h.store.DeleteObject(ctx, key)
}

func (h *Handler) deleteTranscoded(ctx context.Context, key string) error {
	for _, folder := range scanner.HLSFolders(key) {
		if err := h.store.DeleteFolder(ctx, folder); err != nil {
			return err
		}
	}
	return nil
}

// forgetMedia asks user-service to drop the video from history and lists.
func (h *Handler) forgetMedia(ctx context.Context, key string) error {
	target := h.userServiceURL + "/api/user/media?path=" + url.QueryEscape(key)
	req, err := http.NewRequestWithContext(ctx, http.MethodDelete, target, nil)
	if err != nil {
		return err
	}
	resp, err := userServiceClient.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusNoContent {
		return fmt.Errorf("user-service answered %d", resp.StatusCode)
	}
	return nil
}

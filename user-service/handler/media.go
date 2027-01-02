package handler

import (
	"net/http"

	"github.com/gin-gonic/gin"
	"github.com/myflix/user-service/store"
	"gorm.io/gorm"
)

// ForgetMedia removes a deleted video from everyone's history and My List, so
// nobody is offered a file that is gone. media-library-service calls it. Requests
// through the gateway always carry a user id and are refused.
//
// DELETE /api/user/media?path=Movies/Up.mp4
func (h *Handler) ForgetMedia(c *gin.Context) {
	if callerID(c) != 0 {
		c.JSON(http.StatusForbidden, gin.H{"error": "not allowed"})
		return
	}
	mediaPath := c.Query("path")
	if mediaPath == "" {
		c.JSON(http.StatusBadRequest, gin.H{"error": "path query param required"})
		return
	}
	err := h.db.WithContext(c.Request.Context()).Transaction(func(tx *gorm.DB) error {
		if err := tx.Where("media_path = ?", mediaPath).Delete(&store.WatchHistory{}).Error; err != nil {
			return err
		}
		return tx.Where("media_path = ?", mediaPath).Delete(&store.Watchlist{}).Error
	})
	if err != nil {
		c.JSON(http.StatusInternalServerError, gin.H{"error": "failed to clean up history and lists"})
		return
	}
	c.Status(http.StatusNoContent)
}

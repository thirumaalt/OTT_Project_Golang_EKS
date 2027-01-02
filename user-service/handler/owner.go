package handler

import (
	"net/http"
	"strconv"

	"github.com/gin-gonic/gin"
	"github.com/myflix/user-service/store"
)

// userIDHeader is set by api-gateway from the login token. The gateway drops any
// value the client sends. Calls between services do not carry it.
const userIDHeader = "X-User-Id"

// callerID returns the logged-in user's id, or 0 when there is none.
func callerID(c *gin.Context) uint {
	id, err := strconv.ParseUint(c.GetHeader(userIDHeader), 10, 64)
	if err != nil {
		return 0
	}
	return uint(id)
}

// isCaller answers 403 and returns false unless userID is the logged-in user.
func isCaller(c *gin.Context, userID uint) bool {
	if me := callerID(c); me != 0 && me == userID {
		return true
	}
	c.JSON(http.StatusForbidden, gin.H{"error": "not allowed"})
	return false
}

// ownsProfile answers 403 and returns false unless the profile belongs to the
// logged-in user. A profile that does not exist gets the same answer.
func (h *Handler) ownsProfile(c *gin.Context, profileID uint) bool {
	var p store.Profile
	if err := h.db.WithContext(c.Request.Context()).Limit(1).Find(&p, "id = ?", profileID).Error; err != nil {
		c.JSON(http.StatusInternalServerError, gin.H{"error": "failed to check profile"})
		return false
	}
	return isCaller(c, p.UserID)
}

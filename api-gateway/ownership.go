package main

import (
	"net/http"
	"path"
	"strconv"
	"strings"

	"github.com/gin-gonic/gin"
	"github.com/golang-jwt/jwt/v5"
)

// userIDHeader tells the services who is logged in. Only the gateway sets it:
// whatever the client sends under this name is dropped first.
const userIDHeader = "X-User-Id"

// These return every user's rows, and there is no admin role yet.
var internalOnlyPaths = map[string]bool{
	"/api/watchhistory/all": true,
	"/api/analytics/all":    true,
}

const subscriptionUserPrefix = "/api/subscription/user/"

// dropClientUserID runs on every route, public ones included.
func dropClientUserID() gin.HandlerFunc {
	return func(c *gin.Context) {
		c.Request.Header.Del(userIDHeader)
		c.Next()
	}
}

// tokenUserID reads the userId that auth-service puts in the token at login.
func tokenUserID(token *jwt.Token) (uint64, bool) {
	claims, ok := token.Claims.(jwt.MapClaims)
	if !ok {
		return 0, false
	}
	id, ok := claims["userId"].(float64)
	if !ok || id < 1 {
		return 0, false
	}
	return uint64(id), true
}

// ownDataOnly rejects requests that name another user, and passes the logged-in
// user's id on. It must run after authMiddleware.
func ownDataOnly() gin.HandlerFunc {
	return func(c *gin.Context) {
		me := c.GetUint64("userId")
		isMe := func(s string) bool {
			id, err := strconv.ParseUint(s, 10, 64)
			return err == nil && id == me
		}

		reqPath := path.Clean(c.Request.URL.Path)
		allowed := me != 0 && !internalOnlyPaths[reqPath]
		for _, id := range c.Request.URL.Query()["userId"] {
			allowed = allowed && isMe(id)
		}
		if strings.HasPrefix(reqPath, subscriptionUserPrefix) {
			allowed = allowed && isMe(strings.TrimPrefix(reqPath, subscriptionUserPrefix))
		}
		if !allowed {
			c.AbortWithStatusJSON(http.StatusForbidden, gin.H{"error": "not allowed"})
			return
		}

		c.Request.Header.Set(userIDHeader, strconv.FormatUint(me, 10))
		c.Next()
	}
}

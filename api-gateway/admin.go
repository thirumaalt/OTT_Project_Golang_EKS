package main

import (
	"net/http"

	"github.com/gin-gonic/gin"
	"github.com/golang-jwt/jwt/v5"
)

// homeNetworkOnly refuses everything that came in through the Cloudflare tunnel,
// so the admin login can't be reached from myflixt.com or api.myflixt.com.
func homeNetworkOnly() gin.HandlerFunc {
	return func(c *gin.Context) {
		if isExternal(c.Request) {
			c.AbortWithStatusJSON(http.StatusForbidden, gin.H{"error": "not allowed"})
			return
		}
		c.Next()
	}
}

// adminOnly lets through only tokens from the admin login in auth-service.
// Viewer tokens have no role.
func adminOnly() gin.HandlerFunc {
	return func(c *gin.Context) {
		token, ok := verifiedToken(c)
		if !ok {
			return
		}
		claims, _ := token.Claims.(jwt.MapClaims)
		if claims["role"] != "admin" {
			c.AbortWithStatusJSON(http.StatusForbidden, gin.H{"error": "admin only"})
			return
		}
		c.Next()
	}
}

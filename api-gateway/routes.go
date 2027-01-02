package main

import (
	"github.com/gin-gonic/gin"
	"github.com/myflix/api-gateway/proxy"
)

// Viewers may read this path, and the admin may change it.
const metadataPath = "/api/metadata/*path"

func registerRoutes(r *gin.Engine) {
	authURL := envURL("AUTH_BASE_URL", "http://auth-service:8083")
	mediaURL := envURL("MEDIA_BASE_URL", "http://media-library-service:8001")
	transcodingURL := envURL("TRANSCODING_BASE_URL", "http://transcoding-service:8092")
	metadataURL := envURL("METADATA_BASE_URL", "http://metadata-service:8088")
	metadata := proxy.To(metadataURL + "/api/metadata")
	search := proxy.To(envURL("SEARCH_BASE_URL", "http://search-service:8095") + "/api/search")
	recommendation := proxy.To(envURL("RECOMMENDATION_BASE_URL", "http://recommendation-service:8087") + "/api/recommendation")

	// Public: no login needed
	r.Any("/api/auth/*path", proxy.To(authURL+"/api/auth"))

	// Viewers. The catalogue is read-only for them.
	viewer := r.Group("/", authMiddleware(), ownDataOnly())
	viewer.Any("/api/user/*path", proxy.To(envURL("USER_BASE_URL", "http://user-service:8085")+"/api/user"))
	viewer.Any("/api/interaction/*path", proxy.To(envURL("INTERACTION_BASE_URL", "http://interaction-service:8089")+"/api/interaction"))
	viewer.Any("/api/payment/*path", proxy.To(envURL("PAYMENT_BASE_URL", "http://payment-service:8091")+"/api/payment"))
	viewer.Any("/api/subscription/*path", proxy.To(envURL("SUBSCRIPTION_BASE_URL", "http://subscription-service:8093")+"/api/subscription"))
	viewer.Any("/api/analytics/*path", proxy.To(envURL("ANALYTICS_BASE_URL", "http://analytics-service:8086")+"/api/analytics"))
	viewer.Any("/api/watchhistory/*path", proxy.To(envURL("WATCHHISTORY_BASE_URL", "http://watchhistory-service:8090")+"/api/watch-history"))
	viewer.GET("/api/recommendation/*path", recommendation)
	viewer.GET("/api/search/*path", search)
	viewer.GET(metadataPath, metadata)
	viewer.GET("/api/media/*path", proxy.MediaProxy(mediaURL+"/api/media"))

	// Admin dashboard: home network only, with the admin login
	r.POST("/api/admin/login", homeNetworkOnly(), proxy.To(authURL+"/api/admin/login"))

	admin := r.Group("/", homeNetworkOnly(), adminOnly())
	admin.GET("/api/transcoding/status", proxy.To(transcodingURL+"/queue/status"))
	admin.POST("/api/transcoding/transcode", proxy.To(transcodingURL+"/transcode"))
	admin.POST("/api/cms/upload", proxy.Upload(mediaURL+"/api/media/upload"))
	admin.GET("/api/cms/content", proxy.To(mediaURL+"/api/media/library"))
	admin.DELETE("/api/cms/content", proxy.To(mediaURL+"/api/media/library"))
	details := proxy.To(metadataURL + "/api/metadata/details")
	admin.GET("/api/cms/details", details)
	admin.PUT("/api/cms/details", details)
	admin.GET("/api/cms/matches", proxy.To(metadataURL+"/api/metadata/matches"))
	admin.PUT("/api/cms/match", proxy.To(metadataURL+"/api/metadata/match"))
	admin.GET("/api/cms/posters", proxy.To(metadataURL+"/api/metadata/posters"))
	admin.POST(metadataPath, metadata)
	admin.PUT(metadataPath, metadata)
	admin.DELETE(metadataPath, metadata)
	admin.POST("/api/search/*path", search)
	admin.POST("/api/recommendation/*path", recommendation)
}

package main

import (
	"log"
	"net/http"
	"os"

	"github.com/gin-gonic/gin"
	"github.com/grafana/pyroscope-go"
	"github.com/myflix/user-service/handler"
	"github.com/myflix/user-service/store"
	"github.com/myflix/user-service/telemetry"
	"github.com/prometheus/client_golang/prometheus/promhttp"
	"go.opentelemetry.io/otel"
	"go.opentelemetry.io/otel/attribute"
	"go.opentelemetry.io/otel/codes"
	"go.opentelemetry.io/otel/propagation"
	"go.opentelemetry.io/otel/trace"
)

func main() {

	pyroscope.Start(pyroscope.Config{
		ApplicationName: "user-service",
		ServerAddress:   "http://pyroscope:4040",
		ProfileTypes: []pyroscope.ProfileType{
			pyroscope.ProfileCPU,
			pyroscope.ProfileAllocObjects,
			pyroscope.ProfileGoroutines,
		},
	})

	shutdown := telemetry.InitTracer("user-service")
	defer shutdown()

	db := store.Connect(os.Getenv("DATABASE_URL"))
	if err := db.Use(telemetry.NewGormPlugin()); err != nil {
		log.Fatalf("gorm plugin: %v", err)
	}
	store.Migrate(db)

	h := handler.New(db)

	r := gin.Default()
	r.Use(TracingMiddleware())
	r.GET("/actuator/health", func(c *gin.Context) { c.JSON(200, gin.H{"status": "UP"}) })
	r.GET("/metrics", gin.WrapH(promhttp.Handler()))
	u := r.Group("/api/user")
	u.POST("", h.CreateUser)
	u.GET("/by-username", h.GetByUsername) // internal: auth-service calls this post-login
	u.GET("/:id", h.GetUser)

	// Profiles
	u.POST("/profiles", h.CreateProfile)
	u.GET("/profiles", h.GetProfiles) // ?userId=
	u.GET("/profiles/:id", h.GetProfile)
	u.DELETE("/profiles/:id", h.DeleteProfile)

	// Watch history
	u.POST("/history", h.SaveHistory)
	u.GET("/history", h.GetHistory) // ?profileId=

	// Watchlist
	u.POST("/watchlist", h.AddToWatchlist)
	u.DELETE("/watchlist", h.RemoveFromWatchlist) // ?profileId=&mediaPath=
	u.GET("/watchlist", h.GetWatchlist)           // ?profileId=

	u.GET("/trending", h.GetTrending)

	u.DELETE("/media", h.ForgetMedia) // internal: media-library-service calls this when a video is deleted

	port := os.Getenv("PORT")
	if port == "" {
		port = "8085"
	}
	log.Printf("User service listening on :%s", port)
	log.Fatal(r.Run(":" + port))
}

// Prometheus scrapes and kubelet probes hit these many times a minute.
// Tracing them buries real requests in Tempo, so they get no span.
var untracedPaths = map[string]bool{
	"/metrics":       true,
	"/health":        true,
	"/system/health": true,
}

func TracingMiddleware() gin.HandlerFunc {
	tracer := otel.Tracer("user-service") // <- this service's name

	return func(c *gin.Context) {
		if untracedPaths[c.Request.URL.Path] {
			c.Next()
			return
		}

		ctx := otel.GetTextMapPropagator().Extract(
			c.Request.Context(),
			propagation.HeaderCarrier(c.Request.Header),
		)

		route := c.FullPath()
		if route == "" {
			route = "unmatched"
		}

		ctx, span := tracer.Start(
			ctx,
			c.Request.Method+" "+route,
			trace.WithSpanKind(trace.SpanKindServer),
			trace.WithAttributes(
				attribute.String("http.request.method", c.Request.Method),
				attribute.String("http.route", route),
				attribute.String("url.path", c.Request.URL.Path),
			),
		)
		defer span.End()

		c.Request = c.Request.WithContext(ctx)
		c.Next()

		status := c.Writer.Status()
		span.SetAttributes(attribute.Int("http.response.status_code", status))
		if status >= 500 {
			span.SetStatus(codes.Error, http.StatusText(status))
		}
	}
}

package main

import (
	"log"
	"net/http"
	"os"
	"strconv"
	"time"

	"github.com/gin-gonic/gin"
	"github.com/grafana/pyroscope-go"
	"github.com/myflix/watchhistory-service/telemetry"
	"github.com/prometheus/client_golang/prometheus/promhttp"
	"go.opentelemetry.io/otel"
	"go.opentelemetry.io/otel/propagation"
	"gorm.io/driver/postgres"
	"gorm.io/gorm"
	"go.opentelemetry.io/otel/attribute"
	"go.opentelemetry.io/otel/codes"
	"go.opentelemetry.io/otel/trace"
)

type WatchHistory struct {
	ID        uint      `gorm:"primaryKey;autoIncrement" json:"id"`
	UserID    uint      `gorm:"not null;index"           json:"userId"`
	ContentID uint      `gorm:"not null"                 json:"contentId"`
	WatchedAt time.Time `json:"watchedAt"`
}

// TableName gives this service its own table. user-service also defines a model called
// WatchHistory (profile_id/media_path/progress), and both services share one database, so
// the default name "watch_histories" made their AutoMigrates merge into a single table whose
// NOT NULL columns broke each other's inserts.
func (WatchHistory) TableName() string { return "watch_events" }

var db *gorm.DB

func main() {
	pyroscope.Start(pyroscope.Config{
		ApplicationName: "watchhistory-service",
		ServerAddress:   "http://pyroscope:4040",
		ProfileTypes: []pyroscope.ProfileType{
			pyroscope.ProfileCPU,
			pyroscope.ProfileAllocObjects,
			pyroscope.ProfileGoroutines,
		},
	})
	var err error
	db, err = gorm.Open(postgres.Open(os.Getenv("DATABASE_URL")), &gorm.Config{})
	if err != nil {
		log.Fatalf("db connect: %v", err)
	}
	if err := db.Use(telemetry.NewGormPlugin()); err != nil {
		log.Fatalf("otelgorm plugin: %v", err)
	}
	db.AutoMigrate(&WatchHistory{})

	shutdown := telemetry.InitTracer("watchhistory-service")
	defer shutdown()

	r := gin.Default()
	r.Use(TracingMiddleware())
	r.GET("/actuator/health", func(c *gin.Context) { c.JSON(200, gin.H{"status": "UP"}) })
	r.GET("/metrics", gin.WrapH(promhttp.Handler()))
	wh := r.Group("/api/watch-history")
	wh.POST("/record", recordWatch)
	wh.GET("/user", getByUser)
	wh.GET("/all", getAll)

	port := os.Getenv("PORT")
	if port == "" {
		port = "8090"
	}
	log.Fatal(r.Run(":" + port))
}

func recordWatch(c *gin.Context) {
	userID, err1 := strconv.ParseUint(c.Query("userId"), 10, 64)
	contentID, err2 := strconv.ParseUint(c.Query("contentId"), 10, 64)
	if err1 != nil || err2 != nil {
		c.JSON(http.StatusBadRequest, gin.H{"error": "userId and contentId required"})
		return
	}
	wh := WatchHistory{UserID: uint(userID), ContentID: uint(contentID), WatchedAt: time.Now()}
	if err := db.WithContext(c.Request.Context()).Create(&wh).Error; err != nil {
		c.JSON(http.StatusInternalServerError, gin.H{"error": "failed to record watch"})
		return
	}
	c.JSON(http.StatusCreated, wh)
}

func getByUser(c *gin.Context) {
	userID, err := strconv.ParseUint(c.Query("userId"), 10, 64)
	if err != nil {
		c.JSON(http.StatusBadRequest, gin.H{"error": "userId required"})
		return
	}
	var list []WatchHistory
	db.WithContext(c.Request.Context()).Where("user_id = ?", userID).Order("watched_at desc").Find(&list)
	c.JSON(http.StatusOK, list)
}

func getAll(c *gin.Context) {
	var list []WatchHistory
	db.WithContext(c.Request.Context()).Order("watched_at desc").Find(&list)
	c.JSON(http.StatusOK, list)
}

// Prometheus scrapes and kubelet probes hit these many times a minute.
// Tracing them buries real requests in Tempo, so they get no span.
var untracedPaths = map[string]bool{
	"/metrics":       true,
	"/health":        true,
	"/system/health": true,
}

func TracingMiddleware() gin.HandlerFunc {
	tracer := otel.Tracer("watchhistory-service") // <- this service's name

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
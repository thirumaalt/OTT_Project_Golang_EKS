package main

import (
    "log"
    "net/http"
    "os"
    "strconv"
    "strings"
    "time"

    "github.com/gin-gonic/gin"
    "github.com/golang-jwt/jwt/v5"
    "github.com/grafana/pyroscope-go"
    "github.com/myflix/api-gateway/proxy"
    "github.com/myflix/api-gateway/telemetry"
    "github.com/prometheus/client_golang/prometheus"
    "github.com/prometheus/client_golang/prometheus/promhttp"
    "go.opentelemetry.io/otel"
    "go.opentelemetry.io/otel/propagation"
    "go.opentelemetry.io/otel/attribute"
    "go.opentelemetry.io/otel/codes"
    "go.opentelemetry.io/otel/trace"
)

var jwtSecret []byte

var httpRequestsTotal = prometheus.NewCounterVec(
    prometheus.CounterOpts{
        Name: "http_requests_total",
        Help: "Total HTTP requests",
    },
    []string{"method", "path", "status"},
)

var httpRequestDuration = prometheus.NewHistogramVec(
    prometheus.HistogramOpts{
        Name:    "http_request_duration_seconds",
        Help:    "HTTP request latency",
        Buckets: prometheus.DefBuckets,
    },
    []string{"method", "path"},
)

func main() {

    pyroscope.Start(pyroscope.Config{
        ApplicationName: "api-gateway",
        ServerAddress:   "http://pyroscope:4040",
        ProfileTypes: []pyroscope.ProfileType{
            pyroscope.ProfileCPU,
            pyroscope.ProfileAllocObjects,
            pyroscope.ProfileGoroutines,
        },
    })

    prometheus.MustRegister(httpRequestsTotal)
    prometheus.MustRegister(httpRequestDuration)
    secret := os.Getenv("JWT_SECRET")
    if secret == "" {
        log.Fatal("JWT_SECRET env var is required")
    }
    jwtSecret = []byte(secret)

    shutdown := telemetry.InitTracer("api-gateway")
    defer shutdown()

    r := gin.Default()
    r.Use(TracingMiddleware())
    r.Use(MetricsMiddleware())
    // Prometheus metrics endpoint
    r.GET("/metrics", gin.WrapH(promhttp.Handler()))
    r.Use(corsMiddleware())
    r.Use(dropClientUserID())

    // Health
    r.GET("/health", func(c *gin.Context) { c.JSON(200, gin.H{"status": "ok"}) })
    r.GET("/system/health", proxy.SystemHealth)

    registerRoutes(r)

    port := envURL("PORT", "8094")
    log.Printf("API Gateway listening on :%s", port)
    if err := r.Run(":" + port); err != nil {
        log.Fatal(err)
    }
}

func MetricsMiddleware() gin.HandlerFunc {
    return func(c *gin.Context) {

        start := time.Now()

        c.Next()

        httpRequestsTotal.WithLabelValues(
            c.Request.Method,
            c.FullPath(),
            strconv.Itoa(c.Writer.Status()),
        ).Inc()

        httpRequestDuration.WithLabelValues(
            c.Request.Method,
            c.FullPath(),
        ).Observe(time.Since(start).Seconds())
    }
}

// Prometheus scrapes and kubelet probes hit these many times a minute.
// Tracing them buries real requests in Tempo, so they get no span.
var untracedPaths = map[string]bool{
    "/metrics":       true,
    "/health":        true,
    "/system/health": true,
}

func TracingMiddleware() gin.HandlerFunc {
    tracer := otel.Tracer("api-gateway") // <- this service's name

    return func(c *gin.Context) {
        if untracedPaths[c.Request.URL.Path] {
            c.Next()
            return
        }

        incoming := otel.GetTextMapPropagator().Extract(
            c.Request.Context(),
            propagation.HeaderCarrier(c.Request.Header),
        )

        route := c.FullPath()
        if route == "" {
            route = "unmatched"
        }

        opts := []trace.SpanStartOption{
            trace.WithSpanKind(trace.SpanKindServer),
            trace.WithAttributes(
                attribute.String("http.request.method", c.Request.Method),
                attribute.String("http.route", route),
                attribute.String("url.path", c.Request.URL.Path),
            ),
        }

        // Internal service calls: continue their trace.
        // External (Cloudflare): new root, keep theirs as a link.
        parent := incoming
        if isExternal(c.Request) {
            parent = c.Request.Context()
            opts = append(opts,
                trace.WithNewRoot(),
                trace.WithLinks(trace.LinkFromContext(incoming)),
            )
        }

        ctx, span := tracer.Start(parent, c.Request.Method+" "+route, opts...)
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
// Cloudflare adds Cf-Ray to every request; pod-to-pod calls never carry it.
func isExternal(r *http.Request) bool {
    return r.Header.Get("Cf-Ray") != "" || r.Header.Get("Cf-Connecting-Ip") != ""
}


// verifiedToken reads and checks the login token. When that fails it has already
// answered 401, and the caller must stop.
func verifiedToken(c *gin.Context) (*jwt.Token, bool) {
    tokenStr := ""

    // 1. Try Authorization header (standard API calls)
    auth := c.GetHeader("Authorization")
    if len(auth) > 7 && auth[:7] == "Bearer " {
        tokenStr = auth[7:]
    }

    // 2. Fall back to ?token= query param (needed for <video> / HLS streaming
    //    where the browser cannot set custom headers)
    if tokenStr == "" {
        tokenStr = c.Query("token")
    }

    if tokenStr == "" {
        c.AbortWithStatusJSON(http.StatusUnauthorized, gin.H{"error": "missing authorization token"})
        return nil, false
    }
    token, err := jwt.Parse(tokenStr, func(t *jwt.Token) (interface{}, error) {
        if _, ok := t.Method.(*jwt.SigningMethodHMAC); !ok {
            return nil, jwt.ErrSignatureInvalid
        }
        return jwtSecret, nil
    })
    if err != nil {
        c.AbortWithStatusJSON(http.StatusUnauthorized, gin.H{"error": "invalid token: " + err.Error()})
        return nil, false
    }
    return token, true
}

// authMiddleware lets viewers in. Admin tokens have no userId, so they get a 401.
func authMiddleware() gin.HandlerFunc {
    return func(c *gin.Context) {
        token, ok := verifiedToken(c)
        if !ok {
            return
        }
        userID, ok := tokenUserID(token)
        if !ok {
            c.AbortWithStatusJSON(http.StatusUnauthorized, gin.H{"error": "invalid token"})
            return
        }
        c.Set("userId", userID)
        c.Next()
    }
}

func corsMiddleware() gin.HandlerFunc {
    allowedOriginsStr := os.Getenv("ALLOWED_ORIGINS")
    if allowedOriginsStr == "" {
        allowedOriginsStr = "http://localhost:5173"
    }
    allowedOrigins := strings.Split(allowedOriginsStr, ",")
    for i, o := range allowedOrigins {
        allowedOrigins[i] = strings.TrimSpace(o)
    }

    return func(c *gin.Context) {
        origin := c.GetHeader("Origin")
        if origin != "" {
            for _, allowed := range allowedOrigins {
                if allowed == "*" || allowed == origin {
                    c.Header("Access-Control-Allow-Origin", origin)
                    break
                }
            }
        } else {
            if len(allowedOrigins) > 0 {
                c.Header("Access-Control-Allow-Origin", allowedOrigins[0])
            }
        }
        c.Header("Access-Control-Allow-Methods", "GET,POST,PUT,DELETE,PATCH,OPTIONS")
        c.Header("Access-Control-Allow-Headers", "Authorization,Content-Type")
        c.Header("Access-Control-Allow-Credentials", "true")
        if c.Request.Method == http.MethodOptions {
            c.AbortWithStatus(http.StatusNoContent)
            return
        }
        c.Next()
    }
}

func envURL(key, fallback string) string {
    if v := os.Getenv(key); v != "" {
        return v
    }
    return fallback
}
package proxy

import (
	"io"
	"log"
	"net/http"
	"net/url"
	"strings"
	"time"

	"github.com/gin-gonic/gin"
	"go.opentelemetry.io/contrib/instrumentation/net/http/otelhttp"
)

var proxyClient = &http.Client{
	Transport: otelhttp.NewTransport(http.DefaultTransport),
	Timeout:   30 * time.Second,
}

// uploadClient has no time limit, because a large video takes longer than 30 seconds.
var uploadClient = &http.Client{Transport: proxyClient.Transport}

// escapePath encodes the path again, because gin has already decoded it. Without
// this, %3F in a path turns into "?" and adds query params nobody checked.
func escapePath(path string) string {
	return (&url.URL{Path: path}).EscapedPath()
}

// To returns a gin handler that reverse-proxies to the given base URL.
func To(baseURL string) gin.HandlerFunc {
	return func(c *gin.Context) {
		// Extract the wildcard path from gin's *path param
		path := c.Param("path")
		target := strings.TrimRight(baseURL, "/") + escapePath(path)
		if q := c.Request.URL.RawQuery; q != "" {
			target += "?" + q
		}
		forward(c, target, false)
	}
}

// MediaProxy handles media routes with streaming support.
func MediaProxy(baseURL string) gin.HandlerFunc {
	return func(c *gin.Context) {
		path := c.Param("path")
		target := strings.TrimRight(baseURL, "/") + escapePath(path)
		if q := c.Request.URL.RawQuery; q != "" {
			target += "?" + q
		}
		stream := strings.HasPrefix(path, "/stream")
		forward(c, target, stream)
	}
}

// Upload passes the request body on as it arrives. The other handlers read it into
// memory first, and a video doesn't fit in the gateway's 256Mi.
func Upload(target string) gin.HandlerFunc {
	return func(c *gin.Context) {
		send(c, uploadClient, target, c.Request.Body, false)
	}
}

func forward(c *gin.Context, target string, stream bool) {
	body, err := io.ReadAll(c.Request.Body)
	if err != nil {
		c.JSON(http.StatusBadRequest, gin.H{"error": "failed to read request body"})
		return
	}
	send(c, proxyClient, target, strings.NewReader(string(body)), stream)
}

func send(c *gin.Context, client *http.Client, target string, body io.Reader, stream bool) {
	log.Printf("Proxying %s %s", c.Request.Method, target)

	req, err := http.NewRequestWithContext(
		c.Request.Context(),
		c.Request.Method,
		target,
		body,
	)

	if err != nil {
		c.JSON(http.StatusInternalServerError, gin.H{
			"error": "failed to build upstream request",
		})
		return
	}

	if client == uploadClient {
		req.ContentLength = c.Request.ContentLength
	}

	copyHeaders(c.Request.Header, req.Header)

	resp, err := client.Do(req)
	if err != nil {
		log.Printf("Upstream error: %v", err)
		c.JSON(http.StatusBadGateway, gin.H{"error": "upstream service unavailable"})
		return
	}
	defer resp.Body.Close()

	// Copy response headers
	for k, vals := range resp.Header {
		for _, v := range vals {
			c.Header(k, v)
		}
	}
	c.Status(resp.StatusCode)

	if stream {
		streamBody(c, resp.Body)
		return
	}

	io.Copy(c.Writer, resp.Body)
}

// copyHeaders copies every header except Host.
func copyHeaders(from, to http.Header) {
	for k, vals := range from {
		if strings.ToLower(k) == "host" {
			continue
		}
		for _, v := range vals {
			to.Add(k, v)
		}
	}
}

// streamBody sends each chunk to the client as soon as it arrives.
func streamBody(c *gin.Context, body io.Reader) {
	buf := make([]byte, 32*1024)
	for {
		n, readErr := body.Read(buf)
		if n > 0 {
			if _, writeErr := c.Writer.Write(buf[:n]); writeErr != nil {
				return
			}
			c.Writer.Flush()
		}
		if readErr != nil {
			return
		}
	}
}

package handler

import (
	"log"
	"net/http"
	"net/url"
	"regexp"
	"strings"

	"github.com/gin-gonic/gin"
)

// yearAtEnd is the "(1995)" in "Heat (1995)". TMDB's search finds nothing with it.
var yearAtEnd = regexp.MustCompile(`\(\d{4}\)$`)

// Match is one TMDB title that the admin can choose.
type Match struct {
	ID          int    `json:"id"          binding:"required,min=1"`
	Type        string `json:"type"        binding:"required,oneof=movie tv"`
	Title       string `json:"title"`
	Year        string `json:"year"`
	Poster      string `json:"poster"`
	Description string `json:"description"`
}

// GetMatches searches TMDB by name. It changes nothing.
//
// GET /api/metadata/matches?query=Heat
func (h *Handler) GetMatches(c *gin.Context) {
	name := strings.TrimSpace(yearAtEnd.ReplaceAllString(strings.TrimSpace(c.Query("query")), ""))
	if name == "" {
		c.JSON(http.StatusBadRequest, gin.H{"error": "query param required"})
		return
	}
	var found struct {
		Results []struct {
			ID           int
			MediaType    string `json:"media_type"`
			Title        string
			Name         string
			Overview     string
			Poster       string `json:"poster_path"`
			ReleaseDate  string `json:"release_date"`
			FirstAirDate string `json:"first_air_date"`
		}
	}
	if err := tmdbGET(c.Request.Context(), "/search/multi", url.Values{"query": {name}, "page": {"1"}}, &found); err != nil {
		tmdbDown(c, err)
		return
	}
	matches := []Match{}
	for _, r := range found.Results {
		if r.MediaType != "movie" && r.MediaType != "tv" { // a person
			continue
		}
		year, _, _ := strings.Cut(r.ReleaseDate+r.FirstAirDate, "-")
		matches = append(matches, Match{ID: r.ID, Type: r.MediaType, Title: r.Title + r.Name, Year: year, Poster: r.Poster, Description: r.Overview})
	}
	c.JSON(http.StatusOK, gin.H{"matches": matches})
}

// SaveMatch gives a video the details of the TMDB title that the admin chose. Earlier
// edits go, because they were made for the old details.
//
// PUT /api/metadata/match?title=Heat
func (h *Handler) SaveMatch(c *gin.Context) {
	var want Match
	if err := c.ShouldBindJSON(&want); err != nil {
		c.JSON(http.StatusBadRequest, gin.H{"error": err.Error()})
		return
	}
	old, ok := h.titleForEdit(c)
	if !ok {
		return
	}
	ctx := c.Request.Context()
	m, err := fetchTitle(ctx, want.ID, want.Type)
	if err != nil {
		tmdbDown(c, err)
		return
	}

	// The same row, so the plays that recommendations count stay with the video. Title is
	// the video's own name, because search and recommendations find the file by it.
	m.ID = old.ID
	m.Title = strings.TrimSpace(c.Query("title"))
	m.SearchKey = strings.ToLower(m.Title)
	m.MediaPath = customPath + m.SearchKey
	m.Aliases = aliases(c)
	if err := h.replace(ctx, &m); err != nil {
		log.Printf("metadata: saving the match for %q failed: %v", m.Title, err)
		c.JSON(http.StatusInternalServerError, gin.H{"error": "failed to save"})
		return
	}
	respondDetails(c, m)
}

func tmdbDown(c *gin.Context, err error) {
	log.Printf("metadata: %v", err)
	c.JSON(http.StatusBadGateway, gin.H{"error": "TMDB can't be reached, please try again"})
}

package handler

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net/http"
	"net/url"
	"slices"
	"strings"

	"github.com/gin-gonic/gin"
	"github.com/myflix/metadata-service/store"
)

// Details are the fields that the admin can edit. Poster is a TMDB path such as
// "/abc.jpg", because the website and the app add TMDB's address to it.
type Details struct {
	Title       string   `json:"title"       binding:"required,max=200"`
	Description string   `json:"description" binding:"max=5000"`
	Genres      []string `json:"genres"      binding:"max=20,dive,required,max=50"`
	Poster      string   `json:"poster"      binding:"omitempty,startswith=/,max=200"`
}

// Edits holds only what differs from TMDB. nil means not edited.
type Edits struct {
	Title       *string   `json:"title,omitempty"`
	Description *string   `json:"description,omitempty"`
	Genres      *[]string `json:"genres,omitempty"`
	Poster      *string   `json:"poster,omitempty"`
}

func savedEdits(m store.Media) Edits {
	var e Edits
	if m.Edits != nil {
		if err := json.Unmarshal([]byte(*m.Edits), &e); err != nil {
			log.Printf("metadata: bad edits for media %d: %v", m.ID, err)
		}
	}
	return e
}

// apply puts the edits into a TMDB detail object, in TMDB's own field names.
func (e Edits) apply(d map[string]json.RawMessage) {
	set := func(key string, value any) {
		if b, err := json.Marshal(value); err == nil {
			d[key] = b
		}
	}
	if e.Title != nil {
		set("title", *e.Title)
		set("myflix_title", *e.Title) // tells the website to show this and not the file's name
	}
	if e.Description != nil {
		set("overview", *e.Description)
	}
	if e.Poster != nil {
		set("poster_path", *e.Poster)
	}
	if e.Genres != nil {
		genres := make([]gin.H, len(*e.Genres))
		for i, name := range *e.Genres {
			genres[i] = gin.H{"name": name}
		}
		set("genres", genres)
	}
}

// applyColumns puts the edits into the columns that search and recommendations read.
// Title stays as it was: those services find the video file by it.
func (e Edits) applyColumns(m *store.Media) {
	if e.Description != nil {
		m.Description = *e.Description
	}
	if e.Poster != nil {
		m.PosterURL = *e.Poster
	}
	if e.Genres != nil {
		m.Genre = strings.Join(*e.Genres, ", ")
	}
}

// tmdbDetails reads TMDB's own values. A title that TMDB doesn't know has none.
func tmdbDetails(m store.Media) Details {
	var d struct {
		Title    string
		Name     string
		Overview string
		Poster   string `json:"poster_path"`
		Genres   []struct{ Name string }
	}
	if m.TMDBRaw != nil {
		if err := json.Unmarshal([]byte(*m.TMDBRaw), &d); err != nil {
			log.Printf("metadata: bad TMDB data for media %d: %v", m.ID, err)
		}
	}
	res := Details{Title: d.Title, Description: d.Overview, Poster: d.Poster, Genres: []string{}}
	if res.Title == "" {
		res.Title = d.Name
	}
	for _, g := range d.Genres {
		res.Genres = append(res.Genres, g.Name)
	}
	return res
}

// editsFrom keeps the fields of want that differ from TMDB, so saving TMDB's own
// values again removes the edit.
func editsFrom(want, tmdb Details) Edits {
	var e Edits
	if want.Title != tmdb.Title {
		e.Title = &want.Title
	}
	if want.Description != tmdb.Description {
		e.Description = &want.Description
	}
	if want.Poster != tmdb.Poster {
		e.Poster = &want.Poster
	}
	if !slices.Equal(want.Genres, tmdb.Genres) {
		e.Genres = &want.Genres
	}
	return e
}

func (e Edits) on(d Details) Details {
	if e.Title != nil {
		d.Title = *e.Title
	}
	if e.Description != nil {
		d.Description = *e.Description
	}
	if e.Poster != nil {
		d.Poster = *e.Poster
	}
	if e.Genres != nil {
		d.Genres = *e.Genres
	}
	return d
}

// customPath starts the media_path of a row that belongs to one video: TMDB doesn't know
// it, or the admin chose its TMDB title by hand.
const customPath = "custom://"

// jsonText encodes strings, which can't fail.
func jsonText(v any) string {
	b, _ := json.Marshal(v)
	return string(b)
}

// aliases returns the names in ?title= and ?alias= as a JSON list for store.Media.
func aliases(c *gin.Context) *string {
	var names []string
	for _, name := range append(c.QueryArray("alias"), c.Query("title")) {
		name = strings.ToLower(strings.TrimSpace(name))
		if name != "" && !slices.Contains(names, name) {
			names = append(names, name)
		}
	}
	text := jsonText(names)
	return &text
}

// unmatched is the row for a title that TMDB doesn't know. It is saved on the first edit.
func unmatched(title string) store.Media {
	raw := jsonText(map[string]string{"title": title})
	key := strings.ToLower(title)
	return store.Media{MediaPath: customPath + key, Title: title, SearchKey: key, TMDBRaw: &raw}
}

// titleForEdit finds the title that ?title= names. It has answered when ok is false.
func (h *Handler) titleForEdit(c *gin.Context) (m store.Media, ok bool) {
	title := strings.TrimSpace(c.Query("title"))
	if title == "" {
		c.JSON(http.StatusBadRequest, gin.H{"error": "title query param required"})
		return m, false
	}
	m, err := h.findOrFetch(c.Request.Context(), title)
	if errors.Is(err, errNoMatch) || errors.Is(err, errNoKey) {
		return unmatched(title), true
	}
	if err != nil {
		tmdbDown(c, err)
		return m, false
	}
	return m, true
}

func respondDetails(c *gin.Context, m store.Media) {
	tmdb := tmdbDetails(m)
	c.JSON(http.StatusOK, gin.H{
		"matched": m.TMDBId != 0,
		"year":    m.ReleaseYear,
		"tmdb":    tmdb,
		"current": savedEdits(m).on(tmdb),
	})
}

// GetDetails returns what the website shows for a title and what TMDB says.
//
// GET /api/metadata/details?title=Up
func (h *Handler) GetDetails(c *gin.Context) {
	if m, ok := h.titleForEdit(c); ok {
		respondDetails(c, m)
	}
}

// SaveDetails stores the admin's version of a title.
//
// PUT /api/metadata/details?title=Up
func (h *Handler) SaveDetails(c *gin.Context) {
	var want Details
	if err := c.ShouldBindJSON(&want); err != nil {
		c.JSON(http.StatusBadRequest, gin.H{"error": err.Error()})
		return
	}
	if want.Genres == nil {
		want.Genres = []string{}
	}
	m, ok := h.titleForEdit(c)
	if !ok {
		return
	}

	tmdb := tmdbDetails(m)
	m.Description, m.PosterURL, m.Genre = tmdb.Description, tmdb.Poster, strings.Join(tmdb.Genres, ", ")
	edits := editsFrom(want, tmdb)
	edits.applyColumns(&m)
	m.Edits, m.Aliases = nil, aliases(c)
	if edits != (Edits{}) {
		b, err := json.Marshal(edits)
		if err != nil {
			c.JSON(http.StatusInternalServerError, gin.H{"error": "failed to save"})
			return
		}
		saved := string(b)
		m.Edits = &saved
	}

	if err := h.db.WithContext(c.Request.Context()).Omit("Tags").Save(&m).Error; err != nil {
		log.Printf("metadata: saving edits for %q failed: %v", m.Title, err)
		c.JSON(http.StatusInternalServerError, gin.H{"error": "failed to save"})
		return
	}
	respondDetails(c, m)
}

// GetPosters lists TMDB's posters for a title, as paths that fit Details.Poster.
//
// GET /api/metadata/posters?title=Up
func (h *Handler) GetPosters(c *gin.Context) {
	m, ok := h.titleForEdit(c)
	if !ok {
		return
	}
	posters := []string{}
	if m.TMDBId != 0 {
		var err error
		if posters, err = fetchPosters(c.Request.Context(), m); err != nil {
			tmdbDown(c, err)
			return
		}
	}
	c.JSON(http.StatusOK, gin.H{"posters": posters})
}

func fetchPosters(ctx context.Context, m store.Media) ([]string, error) {
	const most = 24
	var res struct {
		Posters []struct {
			Path string `json:"file_path"`
		}
	}
	params := url.Values{"include_image_language": {"en,hi,ta,null"}}
	if err := tmdbGET(ctx, fmt.Sprintf("/%s/%d/images", m.MediaType, m.TMDBId), params, &res); err != nil {
		return nil, err
	}
	posters := []string{}
	for _, p := range res.Posters[:min(most, len(res.Posters))] {
		posters = append(posters, p.Path)
	}
	return posters, nil
}

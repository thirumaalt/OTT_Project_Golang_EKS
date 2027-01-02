package handler

import (
	"database/sql/driver"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/DATA-DOG/go-sqlmock"
	"github.com/gin-gonic/gin"
	"gorm.io/driver/postgres"
	"gorm.io/gorm"
)

const (
	upRaw     = `{"id":14160,"title":"Up","overview":"Balloons.","poster_path":"/up.jpg","release_date":"2009-05-28","genres":[{"id":1,"name":"Animation"}]}`
	upEdits   = `{"title":"Up!","description":"Mine.","genres":["Family"],"poster":"/mine.jpg"}`
	upAsSaved = `{"title":"Up","description":"Balloons.","genres":["Animation"],"poster":"/up.jpg"}`
	upTarget  = "/details?title=Up"
	upAlias   = "&alias=Up+(2009)&alias=up"

	selectMedia = `SELECT \* FROM "media"`
	updateMedia = `UPDATE "media" SET`
)

// fakeTMDB knows only "Up".
func fakeTMDB(w http.ResponseWriter, r *http.Request) {
	replies := map[string]string{
		"/search/multi":       `{"results":[]}`,
		"/movie/14160":        upRaw,
		"/movie/14160/images": `{"posters":[{"file_path":"/a.jpg"},{"file_path":"/b.jpg"}]}`,
	}
	switch r.URL.Query().Get("query") {
	case "Up":
		replies["/search/multi"] = `{"results":[{"id":5,"media_type":"person"},{"id":14160,"media_type":"movie"}]}`
	case "Heat":
		replies["/search/multi"] = `{"results":[{"id":5,"media_type":"person","name":"Heat"},
			{"id":949,"media_type":"movie","title":"Heat","release_date":"1995-12-15","poster_path":"/heat.jpg","overview":"A heist."},
			{"id":7,"media_type":"tv","name":"Heat","first_air_date":""}]}`
	case "Down":
		delete(replies, r.URL.Path)
	}
	body, ok := replies[r.URL.Path]
	if !ok {
		w.WriteHeader(http.StatusInternalServerError)
	}
	_, _ = w.Write([]byte(body))
}

// call sends one request to the real handlers, on a fake database and a fake TMDB.
func call(t *testing.T, sql func(sqlmock.Sqlmock), method, target, body string) *httptest.ResponseRecorder {
	t.Helper()
	tmdb := httptest.NewServer(http.HandlerFunc(fakeTMDB))
	defer tmdb.Close()
	t.Setenv("TMDB_BASE_URL", tmdb.URL)
	t.Setenv("TMDB_API_KEY", "test")

	conn, mock, err := sqlmock.New()
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	db, err := gorm.Open(postgres.New(postgres.Config{Conn: conn}), &gorm.Config{SkipDefaultTransaction: true})
	if err != nil {
		t.Fatal(err)
	}
	sql(mock)

	gin.SetMode(gin.TestMode)
	h := New(db)
	r := gin.New()
	r.GET("/title/:title", h.GetByTitle)
	r.GET("/details", h.GetDetails)
	r.PUT("/details", h.SaveDetails)
	r.GET("/posters", h.GetPosters)
	r.GET("/matches", h.GetMatches)
	r.PUT("/match", h.SaveMatch)
	w := httptest.NewRecorder()
	r.ServeHTTP(w, httptest.NewRequest(method, target, strings.NewReader(body)))
	if err := mock.ExpectationsWereMet(); err != nil {
		t.Error(err)
	}
	return w
}

// stored is the row of "Up". edits is nil or a JSON string.
func stored(id int, edits driver.Value) *sqlmock.Rows {
	return sqlmock.NewRows([]string{"id", "media_path", "title", "tmdb_id", "media_type", "tmdb_raw", "edits"}).
		AddRow(id, "tmdb://14160", "Up", 14160, "movie", upRaw, edits)
}

func found(edits driver.Value) func(sqlmock.Sqlmock) {
	return func(m sqlmock.Sqlmock) { m.ExpectQuery(selectMedia).WillReturnRows(stored(9, edits)) }
}

func missing(m sqlmock.Sqlmock) {
	m.ExpectQuery(selectMedia).WillReturnRows(sqlmock.NewRows([]string{"id"}))
}

// savedRow expects one UPDATE with these values for the columns that edits change.
func savedRow(description, genre, poster string, edits driver.Value) func(sqlmock.Sqlmock) {
	return func(m sqlmock.Sqlmock) {
		found(upEdits)(m)
		v := sqlmock.AnyArg()
		m.ExpectExec(updateMedia).
			WithArgs("tmdb://14160", "Up", description, genre, v, v, v, poster, v, v, v, 14160, "movie", v, upRaw, edits, `["up (2009)","up"]`, 9).
			WillReturnResult(sqlmock.NewResult(0, 1))
	}
}

func check(t *testing.T, w *httptest.ResponseRecorder, status int, parts ...string) {
	t.Helper()
	if w.Code != status {
		t.Errorf("status %d, want %d", w.Code, status)
	}
	for _, part := range parts {
		if !strings.Contains(w.Body.String(), part) {
			t.Errorf("no %s in %s", part, w.Body)
		}
	}
}

func TestDetails(t *testing.T) {
	tests := []struct {
		name, method, target, body string
		sql                        func(sqlmock.Sqlmock)
		status                     int
		parts                      []string
	}{
		{"not edited", http.MethodGet, upTarget, "", found(nil), http.StatusOK,
			[]string{`"current":{"title":"Up"`, `"matched":true`}},
		{"edited", http.MethodGet, upTarget, "", found(upEdits), http.StatusOK,
			[]string{`"current":` + upEdits, `"tmdb":` + upAsSaved}},
		{"broken edits are ignored", http.MethodGet, upTarget, "", found("{"), http.StatusOK,
			[]string{`"current":` + upAsSaved}},
		{"unknown to TMDB", http.MethodGet, "/details?title=Holiday", "", missing, http.StatusOK,
			[]string{`"matched":false`, `"current":{"title":"Holiday","description":"","genres":[],"poster":""}`}},
		{"without a title", http.MethodGet, "/details", "", func(sqlmock.Sqlmock) {}, http.StatusBadRequest, nil},
		{"save", http.MethodPut, upTarget + upAlias, upEdits, savedRow("Mine.", "Family", "/mine.jpg", upEdits), http.StatusOK,
			[]string{`"current":` + upEdits}},
		{"save TMDB's values removes the edit", http.MethodPut, upTarget + upAlias, upAsSaved, savedRow("Balloons.", "Animation", "/up.jpg", nil), http.StatusOK,
			[]string{`"current":` + upAsSaved}},
		{"save without a name", http.MethodPut, upTarget, `{"title":""}`, func(sqlmock.Sqlmock) {}, http.StatusBadRequest, nil},
		{"save a poster from another site", http.MethodPut, upTarget, `{"title":"Up","poster":"https://x.io/a.jpg"}`, func(sqlmock.Sqlmock) {}, http.StatusBadRequest, nil},
		{"save without a title to edit", http.MethodPut, "/details", upEdits, func(sqlmock.Sqlmock) {}, http.StatusBadRequest, nil},
		{"save fails", http.MethodPut, upTarget, upEdits, func(m sqlmock.Sqlmock) {
			found(nil)(m)
			m.ExpectExec(updateMedia).WillReturnError(errors.New("down"))
		}, http.StatusInternalServerError, nil},
		{"save a title unknown to TMDB", http.MethodPut, "/details?title=Holiday", `{"title":"Our holiday"}`, func(m sqlmock.Sqlmock) {
			missing(m)
			m.ExpectQuery(`INSERT INTO "media"`).WillReturnRows(sqlmock.NewRows([]string{"id"}).AddRow(12))
		}, http.StatusOK, []string{`"current":{"title":"Our holiday"`}},
		{"posters", http.MethodGet, "/posters?title=Up", "", found(nil), http.StatusOK, []string{`{"posters":["/a.jpg","/b.jpg"]}`}},
		{"posters of a title unknown to TMDB", http.MethodGet, "/posters?title=Holiday", "", missing, http.StatusOK, []string{`{"posters":[]}`}},
		{"posters without a title", http.MethodGet, "/posters", "", func(sqlmock.Sqlmock) {}, http.StatusBadRequest, nil},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			check(t, call(t, tt.sql, tt.method, tt.target, tt.body), tt.status, tt.parts...)
		})
	}
}

func TestTMDBIsDown(t *testing.T) {
	gone := func(m sqlmock.Sqlmock) {
		m.ExpectQuery(selectMedia).WillReturnRows(sqlmock.NewRows([]string{"id", "tmdb_id", "media_type", "tmdb_raw"}).AddRow(3, 77, "movie", upRaw))
	}
	check(t, call(t, gone, http.MethodGet, "/posters?title=Up", ""), http.StatusBadGateway)
}

// website returns the detail object that the website and the app read.
func website(t *testing.T, w *httptest.ResponseRecorder) map[string]any {
	t.Helper()
	var outer struct{ Data string }
	var inner struct{ Results []map[string]any }
	if err := json.Unmarshal(w.Body.Bytes(), &outer); err != nil {
		t.Fatal(err)
	}
	if err := json.Unmarshal([]byte(outer.Data), &inner); err != nil || len(inner.Results) != 1 {
		t.Fatalf("%v in %s", err, outer.Data)
	}
	return inner.Results[0]
}

func TestWebsiteShowsTheEdits(t *testing.T) {
	d := website(t, call(t, found(upEdits), http.MethodGet, "/title/Up", ""))
	for key, want := range map[string]any{
		"title": "Up!", "myflix_title": "Up!", "overview": "Mine.", "poster_path": "/mine.jpg",
		"release_date": "2009-05-28", "myflix_id": 9.0,
	} {
		if d[key] != want {
			t.Errorf("%s is %v, want %v", key, d[key], want)
		}
	}
	if b, _ := json.Marshal(d["genres"]); string(b) != `[{"name":"Family"}]` {
		t.Errorf("genres %s", b)
	}

	d = website(t, call(t, found(nil), http.MethodGet, "/title/Up", ""))
	if _, ok := d["myflix_title"]; ok || d["title"] != "Up" {
		t.Errorf("not edited, got %v", d)
	}
}

func TestFetchingFromTMDBAgainKeepsTheEdits(t *testing.T) {
	d := website(t, call(t, func(m sqlmock.Sqlmock) {
		missing(m)
		m.ExpectQuery(selectMedia).WillReturnRows(stored(9, upEdits))
		m.ExpectBegin()
		m.ExpectExec(`DELETE FROM "tags"`).WillReturnResult(sqlmock.NewResult(0, 0))
		m.ExpectExec(updateMedia).WillReturnResult(sqlmock.NewResult(0, 1))
		m.ExpectCommit()
	}, http.MethodGet, "/title/Up", ""))
	if d["title"] != "Up!" {
		t.Errorf("title is %v", d["title"])
	}
}

func TestFirstRequestStoresTheTitle(t *testing.T) {
	d := website(t, call(t, func(m sqlmock.Sqlmock) {
		missing(m)
		missing(m)
		m.ExpectQuery(`INSERT INTO "media"`).WillReturnRows(sqlmock.NewRows([]string{"id"}).AddRow(4))
	}, http.MethodGet, "/title/Up", ""))
	if d["title"] != "Up" || d["myflix_id"] != 4.0 {
		t.Errorf("got %v", d)
	}
}

func TestUnknownTitleIsNotFound(t *testing.T) {
	check(t, call(t, missing, http.MethodGet, "/title/Holiday", ""), http.StatusNotFound)
}

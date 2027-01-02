package handler

import (
	"net/http"
	"testing"

	"github.com/DATA-DOG/go-sqlmock"
)

const matchTarget = "/match?title=My.Film&alias=My.Film.x264"

// wrongMatch is the row of a video that TMDB's search matched to another film.
func wrongMatch(m sqlmock.Sqlmock) {
	m.ExpectQuery(selectMedia).WillReturnRows(sqlmock.NewRows([]string{"id", "media_path", "title", "tmdb_id", "media_type", "tmdb_raw", "edits"}).
		AddRow(3, "tmdb://77", "Other", 77, "movie", `{"title":"Other"}`, upEdits))
	m.ExpectBegin()
	m.ExpectExec(`DELETE FROM "tags"`).WithArgs(3).WillReturnResult(sqlmock.NewResult(0, 2))
}

func noSQL(sqlmock.Sqlmock) {}

func TestMatches(t *testing.T) {
	const found = `{"matches":[{"id":949,"type":"movie","title":"Heat","year":"1995","poster":"/heat.jpg","description":"A heist."},` +
		`{"id":7,"type":"tv","title":"Heat","year":"","poster":"","description":""}]}`
	check(t, call(t, noSQL, http.MethodGet, "/matches?query=Heat+(1995)", ""), http.StatusOK, found)
	check(t, call(t, noSQL, http.MethodGet, "/matches?query=Holiday", ""), http.StatusOK, `{"matches":[]}`)
	check(t, call(t, noSQL, http.MethodGet, "/matches?query=+", ""), http.StatusBadRequest)
	check(t, call(t, noSQL, http.MethodGet, "/matches?query=Down", ""), http.StatusBadGateway)
}

func TestSaveMatchReplacesTheDetailsAndTheEdits(t *testing.T) {
	w := call(t, func(m sqlmock.Sqlmock) {
		wrongMatch(m)
		v := sqlmock.AnyArg()
		m.ExpectExec(updateMedia).
			WithArgs("custom://my.film", "My.Film", "Balloons.", "Animation", 2009, v, v, "/up.jpg", v, v, v, 14160, "movie", "my.film", v, nil, `["my.film.x264","my.film"]`, 3).
			WillReturnResult(sqlmock.NewResult(0, 1))
		m.ExpectCommit()
	}, http.MethodPut, matchTarget, `{"id":14160,"type":"movie"}`)
	check(t, w, http.StatusOK, `"current":`+upAsSaved, `"matched":true`)
}

func TestSaveMatchFails(t *testing.T) {
	check(t, call(t, noSQL, http.MethodPut, matchTarget, `{"id":5,"type":"person"}`), http.StatusBadRequest)
	check(t, call(t, noSQL, http.MethodPut, "/match", `{"id":14160,"type":"movie"}`), http.StatusBadRequest)
	check(t, call(t, found(nil), http.MethodPut, matchTarget, `{"id":1,"type":"tv"}`), http.StatusBadGateway)
	check(t, call(t, func(m sqlmock.Sqlmock) {
		wrongMatch(m)
		m.ExpectExec(updateMedia).WillReturnError(http.ErrServerClosed)
		m.ExpectRollback()
	}, http.MethodPut, matchTarget, `{"id":14160,"type":"movie"}`), http.StatusInternalServerError)
}

func TestWebsiteShowsTheNameOfTheMatch(t *testing.T) {
	d := website(t, call(t, func(m sqlmock.Sqlmock) {
		m.ExpectQuery(selectMedia).WillReturnRows(sqlmock.NewRows([]string{"id", "media_path", "title", "tmdb_id", "tmdb_raw"}).
			AddRow(3, "custom://my.film", "My.Film", 14160, upRaw))
	}, http.MethodGet, "/title/My.Film", ""))
	if d["myflix_title"] != "Up" {
		t.Errorf("name is %v", d["myflix_title"])
	}
}

package handler

import (
	"database/sql/driver"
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

// In these tests user 7 owns profile 3, and user 8 is somebody else.

// newTestRouter runs the real handlers on a fake database. Any SQL that a test
// did not announce makes the query fail, so a refused request cannot quietly
// read or change rows.
func newTestRouter(t *testing.T) (*gin.Engine, sqlmock.Sqlmock) {
	t.Helper()
	gin.SetMode(gin.TestMode)
	conn, mock, err := sqlmock.New()
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = conn.Close() })
	db, err := gorm.Open(postgres.New(postgres.Config{Conn: conn}), &gorm.Config{SkipDefaultTransaction: true})
	if err != nil {
		t.Fatal(err)
	}

	h := New(db)
	r := gin.New()
	r.POST("/user", h.CreateUser)
	r.GET("/by-username", h.GetByUsername)
	r.GET("/user/:id", h.GetUser)
	r.POST("/profiles", h.CreateProfile)
	r.GET("/profiles", h.GetProfiles)
	r.GET("/profiles/:id", h.GetProfile)
	r.DELETE("/profiles/:id", h.DeleteProfile)
	r.POST("/history", h.SaveHistory)
	r.GET("/history", h.GetHistory)
	r.POST("/watchlist", h.AddToWatchlist)
	r.DELETE("/watchlist", h.RemoveFromWatchlist)
	r.GET("/watchlist", h.GetWatchlist)
	r.DELETE("/media", h.ForgetMedia)
	return r, mock
}

func rows(cols string, values ...driver.Value) *sqlmock.Rows {
	r := sqlmock.NewRows(strings.Split(cols, ","))
	if len(values) > 0 {
		r.AddRow(values...)
	}
	return r
}

// profile3 announces the ownership lookup.
func profile3(m sqlmock.Sqlmock) {
	m.ExpectQuery(`FROM "profiles" WHERE id = `).WithArgs(3, 1).WillReturnRows(rows("id,user_id,name", 3, 7, "Me"))
}

func TestOwnership(t *testing.T) {
	const entry = `{"id":99,"profileId":3,"mediaPath":"a.mp4","progressSeconds":61,"totalDuration":5400}`
	user7 := func(m sqlmock.Sqlmock) {
		m.ExpectQuery(`FROM "users"`).WillReturnRows(rows("id,username", 7, "me"))
	}

	tests := []struct {
		name, caller, method, target, body string
		sql                                func(sqlmock.Sqlmock)
		status                             int
	}{
		{"sign-up from outside", "7", "POST", "/user", `{"username":"x"}`, nil, 403},
		{"sign-up from a service", "", "POST", "/user", `{"username":"x","email":"x"}`, func(m sqlmock.Sqlmock) {
			m.ExpectQuery(`INSERT INTO "users"`).WillReturnRows(rows("id", 1))
		}, 201},

		{"own user", "7", "GET", "/user/7", "", user7, 200},
		{"another user", "8", "GET", "/user/7", "", nil, 403},
		{"no caller", "", "GET", "/user/7", "", nil, 403},
		{"own username", "7", "GET", "/by-username?username=me", "", user7, 200},
		{"username from auth-service", "", "GET", "/by-username?username=me", "", user7, 200},
		{"another username", "8", "GET", "/by-username?username=me", "", user7, 404},

		{"own profiles", "7", "GET", "/profiles?userId=7", "", func(m sqlmock.Sqlmock) {
			m.ExpectQuery(`FROM "profiles" WHERE user_id = `).WithArgs(7).WillReturnRows(rows("id,user_id", 3, 7))
		}, 200},
		{"another user's profiles", "8", "GET", "/profiles?userId=7", "", nil, 403},
		{"create own profile", "7", "POST", "/profiles", `{"userId":7,"name":"Me"}`, func(m sqlmock.Sqlmock) {
			user7(m)
			m.ExpectQuery(`INSERT INTO "profiles"`).WillReturnRows(rows("id", 3))
		}, 201},
		{"create profile for another user", "8", "POST", "/profiles", `{"userId":7,"name":"Me"}`, nil, 403},
		{"own profile", "7", "GET", "/profiles/3", "", func(m sqlmock.Sqlmock) {
			m.ExpectQuery(`FROM "profiles" WHERE user_id = `).WithArgs(7, 3, 1).WillReturnRows(rows("id,user_id", 3, 7))
		}, 200},
		{"another user's profile", "8", "GET", "/profiles/3", "", func(m sqlmock.Sqlmock) {
			m.ExpectQuery(`FROM "profiles" WHERE user_id = `).WithArgs(8, 3, 1).WillReturnRows(rows("id,user_id"))
		}, 404},
		{"delete own profile", "7", "DELETE", "/profiles/3", "", func(m sqlmock.Sqlmock) {
			profile3(m)
			m.ExpectExec(`DELETE FROM "profiles"`).WithArgs(3).WillReturnResult(sqlmock.NewResult(0, 1))
		}, 204},
		{"delete another user's profile", "8", "DELETE", "/profiles/3", "", profile3, 403},

		{"own history", "7", "GET", "/history?profileId=3", "", func(m sqlmock.Sqlmock) {
			profile3(m)
			m.ExpectQuery(`FROM "watch_histories"`).WithArgs(3).WillReturnRows(rows("id,profile_id", 1, 3))
		}, 200},
		{"another user's history", "8", "GET", "/history?profileId=3", "", profile3, 403},
		{"save own history, id from the client ignored", "7", "POST", "/history", entry, func(m sqlmock.Sqlmock) {
			profile3(m)
			m.ExpectQuery(`FROM "watch_histories"`).WillReturnRows(rows("id"))
			m.ExpectQuery(`INSERT INTO "watch_histories" \("profile_id",`).WillReturnRows(rows("id", 1))
		}, 201},
		{"save another user's history", "8", "POST", "/history", entry, profile3, 403},

		{"own list", "7", "GET", "/watchlist?profileId=3", "", func(m sqlmock.Sqlmock) {
			profile3(m)
			m.ExpectQuery(`FROM "watchlists"`).WithArgs(3).WillReturnRows(rows("id,profile_id", 1, 3))
		}, 200},
		{"another user's list", "8", "GET", "/watchlist?profileId=3", "", profile3, 403},
		{"add to own list, id from the client ignored", "7", "POST", "/watchlist", entry, func(m sqlmock.Sqlmock) {
			profile3(m)
			m.ExpectQuery(`FROM "watchlists"`).WillReturnRows(rows("id"))
			m.ExpectQuery(`INSERT INTO "watchlists" \("profile_id","media_path"\)`).WillReturnRows(rows("id", 1))
		}, 201},
		{"add to another user's list", "8", "POST", "/watchlist", entry, profile3, 403},
		{"remove from own list", "7", "DELETE", "/watchlist?profileId=3&mediaPath=a.mp4", "", func(m sqlmock.Sqlmock) {
			profile3(m)
			m.ExpectExec(`DELETE FROM "watchlists"`).WithArgs(3, "a.mp4").WillReturnResult(sqlmock.NewResult(0, 1))
		}, 204},
		{"remove from another user's list", "8", "DELETE", "/watchlist?profileId=3&mediaPath=a.mp4", "", profile3, 403},

		{"profile that does not exist", "7", "GET", "/history?profileId=3", "", func(m sqlmock.Sqlmock) {
			m.ExpectQuery(`FROM "profiles"`).WillReturnRows(rows("id,user_id"))
		}, 403},
		{"database down", "7", "GET", "/history?profileId=3", "", func(m sqlmock.Sqlmock) {
			m.ExpectQuery(`FROM "profiles"`).WillReturnError(errors.New("down"))
		}, 500},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			r, mock := newTestRouter(t)
			if tt.sql != nil {
				tt.sql(mock)
			}
			w := send(r, tt.caller, tt.method, tt.target, tt.body)
			check(t, w, mock, tt.status)
		})
	}
}

// send makes one request as the given user. An empty caller means the request
// came from another service.
func send(r http.Handler, caller, method, target, body string) *httptest.ResponseRecorder {
	req := httptest.NewRequest(method, target, strings.NewReader(body))
	if caller != "" {
		req.Header.Set(userIDHeader, caller)
	}
	w := httptest.NewRecorder()
	r.ServeHTTP(w, req)
	return w
}

// check compares the status, and makes sure that a refused request returned no
// data and that exactly the announced SQL ran.
func check(t *testing.T, w *httptest.ResponseRecorder, mock sqlmock.Sqlmock, status int) {
	t.Helper()
	if w.Code != status {
		t.Fatalf("status %d, want %d: %s", w.Code, status, w.Body)
	}
	if w.Code == http.StatusForbidden && strings.Contains(w.Body.String(), "profileId") {
		t.Fatalf("refused request still returned data: %s", w.Body)
	}
	if err := mock.ExpectationsWereMet(); err != nil {
		t.Fatal(err)
	}
}

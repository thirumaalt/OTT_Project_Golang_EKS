package handler

import (
	"errors"
	"net/http"
	"net/http/httptest"
	"testing"

	"github.com/DATA-DOG/go-sqlmock"
)

func TestForgetMedia(t *testing.T) {
	const upPath = "/media?path=Movies/Up.mp4"
	tests := []struct {
		name, caller, target string
		sql                  func(sqlmock.Sqlmock)
		status               int
	}{
		{"from media-library-service", "", upPath, func(m sqlmock.Sqlmock) {
			m.ExpectBegin()
			m.ExpectExec(`DELETE FROM "watch_histories" WHERE media_path = `).WithArgs("Movies/Up.mp4").WillReturnResult(sqlmock.NewResult(0, 2))
			m.ExpectExec(`DELETE FROM "watchlists" WHERE media_path = `).WithArgs("Movies/Up.mp4").WillReturnResult(sqlmock.NewResult(0, 1))
			m.ExpectCommit()
		}, http.StatusNoContent},
		{"database error", "", upPath, func(m sqlmock.Sqlmock) {
			m.ExpectBegin()
			m.ExpectExec(`DELETE FROM "watch_histories"`).WillReturnError(errors.New("down"))
			m.ExpectRollback()
		}, http.StatusInternalServerError},
		{"from a viewer", "7", upPath, nil, http.StatusForbidden},
		{"without a path", "", "/media", nil, http.StatusBadRequest},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			r, mock := newTestRouter(t)
			if tt.sql != nil {
				tt.sql(mock)
			}
			req := httptest.NewRequest(http.MethodDelete, tt.target, nil)
			req.Header.Set(userIDHeader, tt.caller)
			w := httptest.NewRecorder()
			r.ServeHTTP(w, req)
			if w.Code != tt.status {
				t.Fatalf("status %d, want %d: %s", w.Code, tt.status, w.Body)
			}
			if err := mock.ExpectationsWereMet(); err != nil {
				t.Fatal(err)
			}
		})
	}
}

package main

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/DATA-DOG/go-sqlmock"
	"github.com/gin-gonic/gin"
	"gorm.io/driver/postgres"
	"gorm.io/gorm"
)

// Order o1 belongs to user 7. User 8 is somebody else.

// findOrder announces the lookup and answers as the database would.
func findOrder(m sqlmock.Sqlmock, caller int) {
	found := sqlmock.NewRows([]string{"id", "user_id", "plan_id"})
	if caller == 7 {
		found.AddRow("o1", 7, "premium")
	}
	m.ExpectQuery(`FROM "payment_orders" WHERE id = \$1 AND user_id = \$2`).WithArgs("o1", caller, 1).WillReturnRows(found)
}

// useFakeDB points the service at a fake database. Any SQL that a test did not
// announce fails.
func useFakeDB(t *testing.T) sqlmock.Sqlmock {
	t.Helper()
	conn, mock, err := sqlmock.New()
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = conn.Close() })
	db, err = gorm.Open(postgres.New(postgres.Config{Conn: conn}), &gorm.Config{SkipDefaultTransaction: true})
	if err != nil {
		t.Fatal(err)
	}
	return mock
}

// send makes one request as the given user.
func send(caller, method, target, body string) *httptest.ResponseRecorder {
	r := gin.New()
	r.POST("/create-order", createOrder)
	r.POST("/capture-payment", capturePayment)
	r.GET("/status/:orderId", getStatus)
	req := httptest.NewRequest(method, target, strings.NewReader(body))
	if caller != "" {
		req.Header.Set("X-User-Id", caller)
	}
	w := httptest.NewRecorder()
	r.ServeHTTP(w, req)
	return w
}

func TestOrderOwnership(t *testing.T) {
	gin.SetMode(gin.TestMode)
	upgraded := ""
	subscription := httptest.NewServer(http.HandlerFunc(func(_ http.ResponseWriter, r *http.Request) {
		upgraded = r.URL.RawQuery
	}))
	defer subscription.Close()
	t.Setenv("SUBSCRIPTION_BASE_URL", subscription.URL)

	const order = `{"userId":7,"planId":"premium","amount":5}`

	tests := []struct {
		name, caller, method, target, body string
		sql                                func(sqlmock.Sqlmock)
		status                             int
		upgraded                           string
	}{
		{"create own order", "7", "POST", "/create-order", order, func(m sqlmock.Sqlmock) {
			m.ExpectExec(`INSERT INTO "payment_orders"`).WillReturnResult(sqlmock.NewResult(0, 1))
		}, 201, ""},
		{"create order for another user", "8", "POST", "/create-order", order, nil, 403, ""},
		{"create order without a caller", "", "POST", "/create-order", order, nil, 403, ""},
		{"own order status", "7", "GET", "/status/o1", "", func(m sqlmock.Sqlmock) { findOrder(m, 7) }, 200, ""},
		{"another user's order status", "8", "GET", "/status/o1", "", func(m sqlmock.Sqlmock) { findOrder(m, 8) }, 404, ""},
		{"capture own order", "7", "POST", "/capture-payment?orderId=o1", "", func(m sqlmock.Sqlmock) {
			findOrder(m, 7)
			m.ExpectExec(`UPDATE "payment_orders"`).WillReturnResult(sqlmock.NewResult(0, 1))
		}, 200, "userId=7&plan=premium"},
		{"capture another user's order", "8", "POST", "/capture-payment?orderId=o1", "", func(m sqlmock.Sqlmock) { findOrder(m, 8) }, 404, ""},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			mock := useFakeDB(t)
			if tt.sql != nil {
				tt.sql(mock)
			}
			upgraded = ""
			w := send(tt.caller, tt.method, tt.target, tt.body)
			if w.Code != tt.status {
				t.Fatalf("status %d, want %d: %s", w.Code, tt.status, w.Body)
			}
			if upgraded != tt.upgraded {
				t.Fatalf("subscription-service got %q, want %q", upgraded, tt.upgraded)
			}
			if err := mock.ExpectationsWereMet(); err != nil {
				t.Fatal(err)
			}
		})
	}
}

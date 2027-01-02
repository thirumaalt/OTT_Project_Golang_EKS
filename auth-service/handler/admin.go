package handler

import (
	"errors"
	"log"
	"net/http"
	"time"

	"github.com/gin-gonic/gin"
	"github.com/golang-jwt/jwt/v5"
	"golang.org/x/crypto/bcrypt"
)

const adminTokenLifetime = 12 * time.Hour

var errNoAdmin = errors.New("ADMIN_USERNAME and ADMIN_PASSWORD are not set")

// Admin is the login for the admin dashboard. The one admin account comes from the
// Secret myflix-admin-secret, not from the users table, so sign-up can't create one.
type Admin struct {
	username     string
	passwordHash []byte
	jwtSecret    []byte
}

// NewAdmin returns an error when the username or password is missing, or when bcrypt
// can't take the password (over 72 bytes).
func NewAdmin(username, password, secret string) (*Admin, error) {
	if username == "" || password == "" {
		return nil, errNoAdmin
	}
	hash, err := bcrypt.GenerateFromPassword([]byte(password), 12)
	if err != nil {
		return nil, err
	}
	return &Admin{username: username, passwordHash: hash, jwtSecret: []byte(secret)}, nil
}

// RegisterAdmin adds the admin login. When it isn't set up, viewers can still log in.
func RegisterAdmin(r *gin.Engine, username, password, secret string) {
	admin, err := NewAdmin(username, password, secret)
	if err != nil {
		log.Printf("admin login is off: %v", err)
		return
	}
	r.POST("/api/admin/login", admin.Login)
}

// Login answers with a token that carries the admin role and no userId, so the
// gateway accepts it for admin routes only.
func (a *Admin) Login(c *gin.Context) {
	var req loginRequest
	if err := c.ShouldBindJSON(&req); err != nil {
		c.JSON(http.StatusBadRequest, gin.H{"error": "username and password required"})
		return
	}
	// Check the password even when the username is wrong, so both take the same time.
	wrongPassword := bcrypt.CompareHashAndPassword(a.passwordHash, []byte(req.Password)) != nil
	if wrongPassword || req.Username != a.username {
		c.JSON(http.StatusUnauthorized, gin.H{"error": "invalid credentials"})
		return
	}

	token, err := jwt.NewWithClaims(jwt.SigningMethodHS512, jwt.MapClaims{
		"sub":  a.username,
		"role": "admin",
		"iat":  time.Now().Unix(),
		"exp":  time.Now().Add(adminTokenLifetime).Unix(),
	}).SignedString(a.jwtSecret)
	if err != nil {
		c.JSON(http.StatusInternalServerError, gin.H{"error": "failed to generate token"})
		return
	}
	c.JSON(http.StatusOK, gin.H{"token": token, "username": a.username})
}

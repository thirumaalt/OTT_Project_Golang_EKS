import React, { createContext, useContext, useMemo, useState } from 'react'

const AuthContext = createContext(null)

function savedUser() {
    const token = localStorage.getItem('token')
    return token ? { token, username: localStorage.getItem('username') } : null
}

export function AuthProvider({ children }) {
    const [user, setUser] = useState(savedUser)

    const value = useMemo(() => {
        const login = async (username, password) => {
            const res = await fetch('/api/admin/login', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ username, password })
            })
            if (res.status === 401) throw new Error('Wrong username or password.')
            if (!res.ok) throw new Error(`Sign-in failed (error ${res.status}). Please try again.`)

            const data = await res.json()
            localStorage.setItem('token', data.token)
            localStorage.setItem('username', data.username)
            setUser({ token: data.token, username: data.username })
        }

        const logout = () => {
            localStorage.removeItem('token')
            localStorage.removeItem('username')
            setUser(null)
        }

        return { user, login, logout, isAuthenticated: !!user }
    }, [user])

    return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>
}

export function useAuth() {
    const context = useContext(AuthContext)
    if (!context) {
        throw new Error('useAuth must be used within AuthProvider')
    }
    return context
}

const API_BASE = '/api'

export async function api(endpoint, options = {}) {
    const token = localStorage.getItem('token')

    const headers = {
        'Content-Type': 'application/json',
        ...(token && { 'Authorization': `Bearer ${token}` }),
        ...options.headers
    }

    const res = await fetch(`${API_BASE}${endpoint}`, {
        ...options,
        headers,
        body: options.body ? JSON.stringify(options.body) : undefined
    })

    if (res.status === 401 || res.status === 403) {
        // Not signed in as admin any more: reloading without a token shows the login page
        localStorage.removeItem('token')
        window.location.reload()
        return
    }

    if (!res.ok) {
        const error = await res.text()
        throw new Error(error || 'API Error')
    }

    return res.json()
}

export { API_BASE }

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
        const text = await res.text()
        throw new Error(errorMessage(text) || `Error ${res.status}`)
    }

    return res.status === 204 ? null : res.json()
}

// Services answer { "error": "..." }, proxies may answer plain text or HTML.
function errorMessage(text) {
    try {
        return JSON.parse(text).error
    } catch {
        return ''
    }
}

export const TMDB_IMAGES = 'https://image.tmdb.org/t/p/w342'

export { API_BASE }

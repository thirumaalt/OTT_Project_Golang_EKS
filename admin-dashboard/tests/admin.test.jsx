import React from 'react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { MemoryRouter } from 'react-router-dom'
import App from '../src/App'

const queue = { pending_count: 2, pending: ['Movies/Up.mp4'], processing: null, completed_count: 5, failed_count: 0 }
const library = { total: 1, results: [{ path: 'Movies/Heat (1995).mp4', category: 'Movies', size: 1048576, modified_time: 1767000000 }] }

let calls
let loginStatus

beforeEach(() => {
    calls = []
    loginStatus = 200
    vi.stubGlobal('fetch', async (url, options = {}) => {
        calls.push({ url, ...options })
        const reply = (status, body) => new Response(JSON.stringify(body), { status })
        if (url === '/api/admin/login') return reply(loginStatus, { token: 'admin-token', username: 'boss' })
        if (url === '/api/transcoding/status') return reply(200, { storage_type: 'local', queue })
        if (url === '/api/cms/content?limit=500') return reply(200, library)
        return reply(404, {})
    })
})

afterEach(() => {
    cleanup()
    localStorage.clear()
    vi.unstubAllGlobals()
})

function open(path = '/') {
    render(<MemoryRouter initialEntries={[path]}><App /></MemoryRouter>)
}

function signIn() {
    fireEvent.change(screen.getByLabelText('Username'), { target: { value: 'boss' } })
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'secret' } })
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }))
}

test('shows only the login until the admin signs in, then logs out again', async () => {
    open()
    expect(screen.queryByText('Content Library')).toBeNull()
    expect(calls).toEqual([])

    signIn()
    await screen.findByText('Total Videos')
    expect(JSON.parse(calls[0].body)).toEqual({ username: 'boss', password: 'secret' })
    expect(calls[1].headers.Authorization).toBe('Bearer admin-token')
    expect(await screen.findByText('1 videos in queue')).toBeTruthy()

    fireEvent.click(screen.getByText('Logout'))
    expect(screen.getByLabelText('Password')).toBeTruthy()
    expect(localStorage.getItem('token')).toBeNull()
})

test.each([
    [401, 'Wrong username or password.'],
    [502, 'Sign-in failed (error 502). Please try again.']
])('explains a failed sign-in with status %i', async (status, message) => {
    loginStatus = status
    open()
    signIn()
    expect((await screen.findByRole('alert')).textContent).toBe(message)
    expect(localStorage.getItem('token')).toBeNull()
})

test('library lists the files that the API returns', async () => {
    localStorage.setItem('token', 'admin-token')
    open('/library')
    expect(await screen.findByText('Heat (1995).mp4')).toBeTruthy()
    expect(screen.getByText('1.00 MB')).toBeTruthy()
})

test('transcoding shows the queue', async () => {
    localStorage.setItem('token', 'admin-token')
    open('/transcoding')
    expect(await screen.findByText('Movies/Up.mp4')).toBeTruthy()
})

import React from 'react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { MemoryRouter } from 'react-router-dom'
import App from '../src/App'

const path = 'Movies/Up (2009).mp4'
const tmdb = { title: 'Up', description: 'Balloons.', genres: ['Animation', 'Family'], poster: '/up.jpg' }
const edited = { ...tmdb, title: 'Up!' }

let calls
let replies

beforeEach(() => {
    calls = []
    replies = {
        'GET /api/cms/content?limit=500': [200, { results: [{ path, title: 'Up', category: 'Movies', size: 1048576, modified_time: 1767000000, transcoded: false }] }],
        'GET /api/transcoding/status': [200, { queue: { pending: [], processing: null } }],
        'GET /api/cms/details?title=Up': [200, { matched: true, tmdb, current: edited }],
        'GET /api/cms/posters?title=Up': [200, { posters: ['/a.jpg', '/b.jpg'] }],
        'PUT /api/cms/details?title=Up': [200, { matched: true, tmdb, current: tmdb }],
        'POST /api/transcoding/transcode': [200, {}],
        'DELETE /api/cms/content?path=Movies%2FUp%20(2009).mp4': [204, null]
    }
    localStorage.setItem('token', 'admin-token')
    vi.stubGlobal('fetch', async (url, { method = 'GET', body } = {}) => {
        const call = `${method} ${url}`
        calls.push({ call, body: body && JSON.parse(body) })
        const [status, answer] = replies[call] || [404, {}]
        return new Response(answer === null ? null : JSON.stringify(answer), { status })
    })
})

afterEach(() => {
    cleanup()
    localStorage.clear()
    vi.unstubAllGlobals()
})

const open = (url = `/title?path=${encodeURIComponent(path)}`) =>
    render(<MemoryRouter initialEntries={[url]}><App /></MemoryRouter>)
const click = async (name) => fireEvent.click(await screen.findByRole('button', { name }))
const sent = (method) => calls.filter(c => c.call.startsWith(method))

test('the library leads to the page of a title', async () => {
    open('/library')
    fireEvent.click(await screen.findByRole('link', { name: 'Manage' }))
    expect(await screen.findByText(path)).toBeTruthy()
    expect((await screen.findByLabelText('Name')).value).toBe('Up!')
})

test('saves edited details with a new poster', async () => {
    open()
    fireEvent.change(await screen.findByLabelText('Name'), { target: { value: 'Up, up' } })
    fireEvent.change(screen.getByLabelText('Description'), { target: { value: 'Mine.' } })
    fireEvent.change(screen.getByLabelText(/^Genres/), { target: { value: 'Family, , Comedy ' } })
    await click('Change poster')
    await click('Poster 2')
    await click('Save')
    expect(await screen.findByText(/^Saved/)).toBeTruthy()
    expect(sent('PUT')[0].body).toEqual({ title: 'Up, up', description: 'Mine.', genres: ['Family', 'Comedy'], poster: '/b.jpg' })
})

test("can go back to TMDB's details", async () => {
    open()
    await click("Use TMDB's details")
    await click('Save')
    await screen.findByText(/^Saved/)
    expect(sent('PUT')[0].body).toEqual(tmdb)
})

test('explains why saving failed', async () => {
    replies['PUT /api/cms/details?title=Up'] = [500, { error: 'failed to save' }]
    open()
    await click('Save')
    expect(await screen.findByText('failed to save')).toBeTruthy()
})

test('a title that TMDB does not know has no poster to choose', async () => {
    replies['GET /api/cms/details?title=Up'] = [200, { matched: false, tmdb, current: { title: 'Up', description: '', genres: [], poster: '' } }]
    open()
    expect(await screen.findByText(/TMDB has no match for this video/)).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'Change poster' })).toBeNull()
})

test('deletes only after the confirmation', async () => {
    open()
    await click('Delete video')
    await click('Cancel')
    expect(sent('DELETE')).toEqual([])

    await click('Delete video')
    await click('Yes, delete for good')
    expect(await screen.findByRole('link', { name: 'Manage' })).toBeTruthy()
    expect(sent('DELETE')).toHaveLength(1)
})

test('stays on the page when deleting failed', async () => {
    replies['DELETE /api/cms/content?path=Movies%2FUp%20(2009).mp4'] = [502, null]
    open()
    await click('Delete video')
    await click('Yes, delete for good')
    expect(await screen.findByText('Error 502')).toBeTruthy()
})

test('can not delete a video while it is transcoded', async () => {
    replies['GET /api/transcoding/status'] = [200, { queue: { processing: `/media/${path}` } }]
    open()
    expect(await screen.findByText('🔄 Transcoding now')).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'Delete video' })).toBeNull()
})

test('starts transcoding and shows that it waits', async () => {
    open()
    await screen.findByText('❌ Not transcoded')
    replies['GET /api/transcoding/status'] = [200, { queue: { pending: [`/media/${path}`] } }]
    await click('Transcode now')
    expect(await screen.findByText('⏳ Waiting to be transcoded')).toBeTruthy()
    expect(sent('POST')[0].body).toEqual({ path })
})

test('says when the video is not in the library', async () => {
    open('/title?path=Movies%2FGone.mp4')
    expect((await screen.findByRole('alert')).textContent).toBe('This video is not in the library.')
    await waitFor(() => expect(screen.queryByText('Delete video')).toBeNull())
})

// The title is what media-library-service makes of the file name.
test.each([
    ['Heat [1995].mkv', 'Heat', ['Heat']],
    ['Mr. Bean (1997).mp4', 'Mr. Bean', ['Mr', 'Mr. Bean']],
    ['Up.2009.BluRay.mp4', 'Up..BluRay', ['Up.', 'Up..BluRay', 'Up.2009.BluRay']]
])('knows every name that %s is looked up by', async (file, title, names) => {
    Object.assign(replies['GET /api/cms/content?limit=500'][1].results[0], { path: `Movies/${file}`, title })
    open(`/title?path=${encodeURIComponent(`Movies/${file}`)}`)
    await waitFor(() => expect(sent('GET /api/cms/details')).toHaveLength(1))
    const query = new URLSearchParams(sent('GET /api/cms/details')[0].call.split('?')[1])
    expect([query.get('title'), ...query.getAll('alias')]).toEqual(names)
})

test('refreshes the details with the match that the admin chooses', async () => {
    const found = { title: 'Heat', description: 'A heist.', genres: ['Crime'], poster: '/heat.jpg' }
    replies['GET /api/cms/matches?query=Heat'] = [200, { matches: [
        { id: 949, type: 'movie', title: 'Heat', year: '1995', poster: '/heat.jpg', description: 'A heist.' },
        { id: 7, type: 'tv', title: 'Heat', year: '', poster: '', description: '' }
    ] }]
    replies['PUT /api/cms/match?title=Up'] = [200, { matched: true, tmdb: found, current: found }]
    open()
    fireEvent.change(await screen.findByLabelText('Name'), { target: { value: 'Heat' } })
    await click('Refresh metadata')
    expect(await screen.findByText('TV show')).toBeTruthy()
    expect(sent('PUT')).toEqual([])

    await click(/Heat \(1995\)/)
    expect(await screen.findByText(/^Saved/)).toBeTruthy()
    expect(sent('PUT')).toEqual([{ call: 'PUT /api/cms/match?title=Up', body: { id: 949, type: 'movie' } }])
    expect(screen.getByLabelText('Description').value).toBe('A heist.')
    expect(screen.queryByText('Which one is it?')).toBeNull()
})

test('a name that TMDB does not find changes nothing', async () => {
    replies['GET /api/cms/matches?query=Up!'] = [200, { matches: [] }]
    open()
    await click('Refresh metadata')
    expect(await screen.findByText('TMDB found nothing for this name')).toBeTruthy()
    await click('Cancel')
    expect(screen.queryByText('TMDB found nothing for this name')).toBeNull()
    expect(screen.getByLabelText('Name').value).toBe('Up!')
    expect(sent('PUT')).toEqual([])
})

test('a file named only after a year has no details to edit', async () => {
    Object.assign(replies['GET /api/cms/content?limit=500'][1].results[0], { path: 'Movies/1917.mp4', title: '' })
    open('/title?path=Movies%2F1917.mp4')
    expect(await screen.findByText(/only a year/)).toBeTruthy()
    expect(screen.getByRole('button', { name: 'Delete video' })).toBeTruthy()
    expect(sent('GET /api/cms/details')).toEqual([])
})

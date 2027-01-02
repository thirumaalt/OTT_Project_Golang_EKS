import React from 'react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'

// jsdom can't play video, so this stands in for hls.js.
const players = vi.hoisted(() => [])
const support = vi.hoisted(() => ({ hlsjs: true }))
vi.mock('hls.js', () => ({
  default: class {
    static isSupported = () => support.hlsjs
    static Events = { MANIFEST_PARSED: 'parsed', LEVEL_SWITCHED: 'switched', ERROR: 'error' }
    levels = [{ height: 480 }, { height: 1080 }]
    autoLevelEnabled = true
    handlers = {}
    destroy = vi.fn()
    attachMedia = vi.fn()
    constructor() { players.push(this) }
    loadSource(src) { this.src = src }
    on(event, handler) { this.handlers[event] = handler }
  }
}))

const up = { path: 'Movies/Up (2009).mp4', title: 'Up', hls_url: '/api/media/hls/Movies_Up (2009)_mp4/master.m3u8' }
const odd = { path: 'Movies/Up #1?.mp4', title: 'Up', hls_url: '/api/media/hls/Movies_Up #1?_mp4/master.m3u8' }
const plain = { path: 'Movies/Up.mp4', title: 'Up' }
const original = (item) => `http://localhost:8094/api/media/stream?path=${encodeURIComponent(item.path)}&token=t`

let library
let history

beforeEach(() => {
  players.length = 0
  support.hlsjs = true
  history = []
  for (const [key, value] of Object.entries({ token: 't', userId: '1', username: 'v', activeProfile: '{"id":1,"name":"Kid"}' })) {
    localStorage.setItem(key, value)
  }
  vi.spyOn(HTMLMediaElement.prototype, 'play').mockResolvedValue()
  vi.spyOn(HTMLMediaElement.prototype, 'load').mockReturnValue()
  vi.stubGlobal('ResizeObserver', class { observe() {} unobserve() {} disconnect() {} })
  vi.stubGlobal('fetch', async (url) => {
    const { pathname } = new URL(url)
    const replies = { '/api/media/library': { total: library.length, results: library }, '/api/user/history': history, '/api/user/trending': [], '/api/user/watchlist': [] }
    return new Response(JSON.stringify(replies[pathname] ?? {}), { headers: { 'Content-Type': 'application/json' } })
  })
})

afterEach(() => {
  cleanup()
  localStorage.clear()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

// show loads the modules again, because the library is kept for as long as the page is open.
async function show(...files) {
  library = files
  vi.resetModules()
  const { default: App } = await import('../src/App')
  render(<App />)
}

function play(button) {
  fireEvent.click(button)
  return waitFor(() => {
    const video = document.querySelector('video')
    expect(video).toBeTruthy()
    return video
  })
}

// open shows the page and plays its featured video.
async function open(...files) {
  await show(...files)
  return play((await screen.findAllByRole('button', { name: /Play/ }))[0])
}

test('plays the transcoded files and offers their qualities', async () => {
  await open(up)
  expect(players[0].src).toBe('http://localhost:8094/api/media/hls/Movies_Up%20(2009)_mp4/master.m3u8?token=t')
  act(() => players[0].handlers.parsed())
  fireEvent.click(screen.getByTitle('Quality'))
  expect(screen.getByText('1080p')).toBeTruthy()

  act(() => players[0].handlers.switched('', { level: 1 }))
  expect(screen.getByText('Auto').className).toContain('font-bold')
  players[0].autoLevelEnabled = false
  act(() => players[0].handlers.switched('', { level: 1 }))
  expect(screen.getByText('1080p').className).toContain('font-bold')
})

test('encodes characters that have a meaning in an address', async () => {
  await open(odd)
  expect(players[0].src).toBe('http://localhost:8094/api/media/hls/Movies_Up%20%231%3F_mp4/master.m3u8?token=t')
})

test('finds the transcoded files for a video from the history', async () => {
  history = [{ id: 1, mediaPath: up.path, progressSeconds: 30, totalDuration: 60 }]
  await show(up)
  let row = await screen.findByText(/^continue watching$/i)
  while (!within(row).queryByRole('button', { name: 'Play' })) row = row.parentElement
  await play(within(row).getByRole('button', { name: 'Play' }))
  expect(players[0].src).toContain('/master.m3u8')
})

test('plays the original when there are no transcoded files', async () => {
  const video = await open(plain)
  expect(players).toHaveLength(0)
  expect(video.src).toBe(original(plain))
})

test('goes on with the original when the transcoded files are broken', async () => {
  const video = await open(up)
  act(() => players[0].handlers.parsed())
  video.currentTime = 12
  act(() => players[0].handlers.error('', { fatal: false }))
  expect(players[0].destroy).not.toHaveBeenCalled()

  act(() => players[0].handlers.error('', { fatal: true }))
  expect(players[0].destroy).toHaveBeenCalled()
  expect(video.src).toBe(original(up))
  expect(video.currentTime).toBe(12)
  expect(screen.queryByTitle('Quality')).toBeNull()
})

test('uses the browser itself where hls.js does not run', async () => {
  support.hlsjs = false
  vi.spyOn(HTMLMediaElement.prototype, 'canPlayType').mockReturnValue('maybe')
  const video = await open(up)
  expect(video.src).toContain('/master.m3u8?token=t')
  fireEvent.error(video)
  expect(video.src).toBe(original(up))
})

test('starts without sound when the browser does not allow sound', async () => {
  HTMLMediaElement.prototype.play.mockRejectedValueOnce(new Error('not allowed'))
  const video = await open(plain)
  await waitFor(() => expect(video.muted).toBe(true))
})

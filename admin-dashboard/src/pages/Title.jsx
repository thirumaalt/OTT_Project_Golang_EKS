import React, { useCallback, useEffect, useState } from 'react'
import { Link, useNavigate, useSearchParams } from 'react-router-dom'
import { api } from '../api/client'
import DetailsForm from '../components/DetailsForm'
import DeleteVideo from '../components/DeleteVideo'

const withoutExtension = (name) => name.replace(/\.[^/.]+$/, '')
const withoutYear = (name) => name.trimEnd().replace(/[([]?\d{4}[)\]]?$/, '').trim()

// Every name that the website and the app look a video up by. The first is the one of its
// card, see MediaCard.jsx in the website; the others are for the featured video, the app
// and the history.
function lookupNames(video) {
    const fromFile = withoutYear(withoutExtension(video.path.split('/').pop()))
    const names = [video.title, fromFile].flatMap(name => [withoutYear(withoutExtension(name)), name])
    return [...new Set(names)].filter(Boolean)
}

function transcodingState(video, queue) {
    const isThis = (file) => typeof file === 'string' && file.endsWith(`/${video.path}`)
    if (isThis(queue.processing)) return 'processing'
    if (video.transcoded) return 'done'
    return (queue.pending || []).some(isThis) ? 'waiting' : 'none'
}

const STATE_LABELS = {
    processing: '🔄 Transcoding now',
    done: '✅ Transcoded',
    waiting: '⏳ Waiting to be transcoded',
    none: '❌ Not transcoded'
}

export default function Title() {
    const [params] = useSearchParams()
    const path = params.get('path')
    const navigate = useNavigate()
    const [video, setVideo] = useState(null)
    const [queue, setQueue] = useState({})
    const [error, setError] = useState('')

    const load = useCallback(async () => {
        try {
            const [library, status] = await Promise.all([api('/cms/content?limit=500'), api('/transcoding/status')])
            const found = (library.results || []).find(item => item.path === path)
            setVideo(found || null)
            setQueue(status.queue || {})
            setError(found ? '' : 'This video is not in the library.')
        } catch (err) {
            setError(err.message)
        }
    }, [path])

    useEffect(() => {
        load()
        const timer = setInterval(load, 5000)
        return () => clearInterval(timer)
    }, [load])

    const transcode = async () => {
        try {
            await api('/transcoding/transcode', { method: 'POST', body: { path } })
            await load()
        } catch (err) {
            setError(err.message)
        }
    }

    const names = video ? lookupNames(video) : []
    const state = video && transcodingState(video, queue)

    return (
        <div className="max-w-5xl">
            <Link to="/library" className="text-slate-400 hover:text-white text-sm">← Content Library</Link>
            {error && <div role="alert" className="bg-red-900/50 border border-red-700 p-4 rounded-lg mt-4 text-red-200">{error}</div>}

            {video && (
                <>
                    <h1 className="text-3xl font-bold mt-2 mb-6">{video.title || video.path.split('/').pop()}</h1>
                    {names.length > 0
                        ? <DetailsForm names={names} />
                        : <p className="text-amber-300 text-sm">The website finds no details for a file whose name is only a year. Upload it with a longer name to edit them.</p>}

                    <section className="bg-slate-800 rounded-xl p-6 mt-6">
                        <h2 className="text-xl font-semibold mb-4">File</h2>
                        <p className="font-mono text-sm break-all">{video.path}</p>
                        <p className="text-slate-400 text-sm mt-1">
                            {(video.size / 1024 / 1024).toFixed(2)} MB, added {new Date(video.modified_time * 1000).toLocaleString()}
                        </p>
                        <div className="flex items-center gap-4 mt-4">
                            <span>{STATE_LABELS[state]}</span>
                            {state === 'none' && (
                                <button onClick={transcode} className="px-4 py-2 bg-indigo-600 hover:bg-indigo-700 rounded-lg text-sm font-medium transition">
                                    Transcode now
                                </button>
                            )}
                        </div>
                    </section>

                    <DeleteVideo path={video.path} transcoding={state === 'processing'} onDeleted={() => navigate('/library')} />
                </>
            )}
        </div>
    )
}

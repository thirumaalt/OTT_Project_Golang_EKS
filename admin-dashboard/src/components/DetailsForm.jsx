import React, { useEffect, useState } from 'react'
import PropTypes from 'prop-types'
import { api } from '../api/client'

const TMDB_IMAGES = 'https://image.tmdb.org/t/p/w342'
const inputClass = 'w-full px-4 py-2 bg-slate-900 border border-slate-700 rounded-lg focus:outline-none focus:border-indigo-500'

const toForm = (details) => ({ ...details, genres: details.genres.join(', ') })
const fromForm = (form) => ({ ...form, genres: form.genres.split(',').map(g => g.trim()).filter(Boolean) })

// title is the name that the website looks the video up by.
export default function DetailsForm({ title }) {
    const query = `title=${encodeURIComponent(title)}`
    const [saved, setSaved] = useState(null)
    const [form, setForm] = useState(null)
    const [posters, setPosters] = useState(null)
    const [message, setMessage] = useState(null)
    const [saving, setSaving] = useState(false)

    const fail = (err) => setMessage({ ok: false, text: err.message })

    useEffect(() => {
        api(`/cms/details?${query}`)
            .then(data => {
                setSaved(data)
                setForm(toForm(data.current))
            })
            .catch(fail)
    }, [query])

    const change = (field) => (e) => setForm(prev => ({ ...prev, [field]: e.target.value }))

    const showPosters = () => api(`/cms/posters?${query}`).then(data => setPosters(data.posters)).catch(fail)

    const choosePoster = (poster) => {
        setForm(prev => ({ ...prev, poster }))
        setPosters(null)
    }

    const save = async (e) => {
        e.preventDefault()
        setSaving(true)
        setMessage(null)
        try {
            const data = await api(`/cms/details?${query}`, { method: 'PUT', body: fromForm(form) })
            setSaved(data)
            setForm(toForm(data.current))
            setMessage({ ok: true, text: 'Saved. The website shows it after a refresh.' })
        } catch (err) {
            fail(err)
        }
        setSaving(false)
    }

    return (
        <section className="bg-slate-800 rounded-xl p-6">
            <h2 className="text-xl font-semibold mb-4">Details</h2>
            {message && (
                <output className={`block mb-4 text-sm ${message.ok ? 'text-emerald-400' : 'text-red-300'}`}>{message.text}</output>
            )}

            {form && (
                <form onSubmit={save} className="flex flex-col md:flex-row gap-6">
                    <div className="w-44 flex-shrink-0">
                        {form.poster
                            ? <img src={TMDB_IMAGES + form.poster} alt="Poster" className="w-full rounded-lg" />
                            : <div className="aspect-[2/3] bg-slate-900 rounded-lg flex items-center justify-center text-slate-500 text-sm">No poster</div>}
                        {saved.matched && (
                            <button type="button" onClick={showPosters} className="w-full mt-3 py-2 bg-slate-700 hover:bg-slate-600 rounded-lg text-sm transition">
                                Change poster
                            </button>
                        )}
                    </div>

                    <div className="flex-1 space-y-4">
                        {!saved.matched && (
                            <p className="text-amber-300 text-sm">TMDB doesn't know this title, so only what you enter here is shown, without a poster.</p>
                        )}
                        <label className="block text-sm text-slate-400">
                            <span>Name</span>
                            <input value={form.title} onChange={change('title')} required maxLength={200} className={`${inputClass} mt-1 text-white`} />
                        </label>
                        <label className="block text-sm text-slate-400">
                            <span>Description</span>
                            <textarea value={form.description} onChange={change('description')} rows={5} maxLength={5000} className={`${inputClass} mt-1 text-white`} />
                        </label>
                        <label className="block text-sm text-slate-400">
                            <span>Genres, separated by commas</span>
                            <input value={form.genres} onChange={change('genres')} className={`${inputClass} mt-1 text-white`} />
                        </label>
                        <p className="text-slate-500 text-xs">Videos that TMDB counts as the same title share these details.</p>
                        <div className="flex gap-3">
                            <button type="submit" disabled={saving} className="px-6 py-2 bg-indigo-600 hover:bg-indigo-700 disabled:opacity-50 rounded-lg font-medium transition">
                                {saving ? 'Saving...' : 'Save'}
                            </button>
                            {saved.matched && (
                                <button type="button" onClick={() => setForm(toForm(saved.tmdb))} className="px-4 py-2 bg-slate-700 hover:bg-slate-600 rounded-lg text-sm transition">
                                    Use TMDB's details
                                </button>
                            )}
                        </div>
                    </div>
                </form>
            )}

            {posters && (
                <div className="mt-6">
                    <h3 className="font-semibold mb-3">{posters.length ? 'Choose a poster, then save' : 'TMDB has no other posters'}</h3>
                    <div className="grid grid-cols-3 md:grid-cols-6 gap-3">
                        {posters.map((poster, i) => (
                            <button key={poster} type="button" onClick={() => choosePoster(poster)} className="rounded-lg overflow-hidden hover:ring-2 ring-indigo-500">
                                <img src={TMDB_IMAGES + poster} alt={`Poster ${i + 1}`} loading="lazy" className="w-full" />
                            </button>
                        ))}
                    </div>
                </div>
            )}
        </section>
    )
}

DetailsForm.propTypes = { title: PropTypes.string.isRequired }

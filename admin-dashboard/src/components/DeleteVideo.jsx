import React, { useState } from 'react'
import PropTypes from 'prop-types'
import { api } from '../api/client'

export default function DeleteVideo({ path, transcoding, onDeleted }) {
    const [asking, setAsking] = useState(false)
    const [deleting, setDeleting] = useState(false)
    const [error, setError] = useState('')

    const remove = async () => {
        setDeleting(true)
        setError('')
        try {
            await api(`/cms/content?path=${encodeURIComponent(path)}`, { method: 'DELETE' })
            onDeleted()
        } catch (err) {
            setError(err.message)
            setDeleting(false)
        }
    }

    return (
        <section className="bg-slate-800 rounded-xl p-6 mt-6 border border-red-900/50">
            <h2 className="text-xl font-semibold mb-2">Delete this video</h2>
            {transcoding && <p className="text-slate-400 text-sm">It is being transcoded. You can delete it when that is done.</p>}

            {!transcoding && !asking && (
                <button onClick={() => setAsking(true)} className="px-4 py-2 bg-red-600/20 text-red-300 hover:bg-red-600 hover:text-white rounded-lg text-sm font-medium transition">
                    Delete video
                </button>
            )}

            {!transcoding && asking && (
                <div role="alertdialog" aria-label="Confirm delete">
                    <p className="text-sm mb-4">
                        Delete <strong className="break-all">{path}</strong> and its transcoded files for good? It is also
                        removed from everyone's history and My List. This can't be undone.
                    </p>
                    <div className="flex gap-3">
                        <button onClick={remove} disabled={deleting} className="px-4 py-2 bg-red-600 hover:bg-red-700 disabled:opacity-50 rounded-lg text-sm font-semibold transition">
                            {deleting ? 'Deleting...' : 'Yes, delete for good'}
                        </button>
                        <button onClick={() => setAsking(false)} disabled={deleting} className="px-4 py-2 bg-slate-700 hover:bg-slate-600 rounded-lg text-sm transition">
                            Cancel
                        </button>
                    </div>
                </div>
            )}
            {error && <p role="alert" className="text-red-300 text-sm mt-3">{error}</p>}
        </section>
    )
}

DeleteVideo.propTypes = {
    path: PropTypes.string.isRequired,
    transcoding: PropTypes.bool.isRequired,
    onDeleted: PropTypes.func.isRequired
}

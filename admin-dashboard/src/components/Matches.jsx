import React from 'react'
import PropTypes from 'prop-types'
import { TMDB_IMAGES } from '../api/client'

// The TMDB titles that fit a name, for the admin to choose the right one.
export default function Matches({ matches, disabled, onChoose, onCancel }) {
    return (
        <div className="mt-6">
            <div className="flex items-center justify-between gap-4">
                <h3 className="font-semibold">{matches.length ? 'Which one is it?' : 'TMDB found nothing for this name'}</h3>
                <button type="button" onClick={onCancel} className="px-3 py-1 bg-slate-700 hover:bg-slate-600 rounded-lg text-sm transition">Cancel</button>
            </div>
            <p className="text-slate-400 text-sm mt-1 mb-4">
                {matches.length
                    ? 'The one you choose replaces the name, description, genres and poster above, including your own changes.'
                    : 'Check the spelling, or try the original name without extra words.'}
            </p>
            <div className="grid grid-cols-1 md:grid-cols-2 gap-3">
                {matches.map(match => (
                    <button
                        key={`${match.type}${match.id}`}
                        type="button"
                        disabled={disabled}
                        onClick={() => onChoose(match)}
                        className="flex gap-4 p-3 text-left bg-slate-900 hover:ring-2 ring-indigo-500 disabled:opacity-50 rounded-lg"
                    >
                        {match.poster
                            ? <img src={TMDB_IMAGES + match.poster} alt="" loading="lazy" className="w-16 h-24 object-cover rounded flex-shrink-0" />
                            : <span className="w-16 h-24 bg-slate-800 rounded flex-shrink-0" />}
                        <span>
                            <span className="block font-medium">{match.title} {match.year && `(${match.year})`}</span>
                            <span className="block text-xs text-slate-400 mb-1">{match.type === 'tv' ? 'TV show' : 'Movie'}</span>
                            <span className="text-sm text-slate-300 line-clamp-3">{match.description}</span>
                        </span>
                    </button>
                ))}
            </div>
        </div>
    )
}

Matches.propTypes = {
    matches: PropTypes.arrayOf(PropTypes.shape({
        id: PropTypes.number.isRequired,
        type: PropTypes.string.isRequired,
        title: PropTypes.string.isRequired,
        year: PropTypes.string,
        poster: PropTypes.string,
        description: PropTypes.string
    })).isRequired,
    disabled: PropTypes.bool.isRequired,
    onChoose: PropTypes.func.isRequired,
    onCancel: PropTypes.func.isRequired
}

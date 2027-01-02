import React, { useState } from 'react'
import { useAuth } from '../context/AuthContext'

export default function Login() {
    const { login } = useAuth()
    const [username, setUsername] = useState('')
    const [password, setPassword] = useState('')
    const [error, setError] = useState('')
    const [loading, setLoading] = useState(false)

    const handleSubmit = async (e) => {
        e.preventDefault()
        setLoading(true)
        setError('')
        try {
            await login(username, password)
        } catch (err) {
            setError(err.message)
            setLoading(false)
        }
    }

    const inputClass = 'w-full px-4 py-3 bg-slate-900 border border-slate-700 rounded-lg text-white focus:outline-none focus:border-indigo-500'

    return (
        <div className="min-h-screen bg-slate-900 flex items-center justify-center p-4">
            <form onSubmit={handleSubmit} className="w-full max-w-sm bg-slate-800 rounded-xl p-8 space-y-5">
                <h1 className="text-2xl font-bold text-white">🎬 MyFlix Admin</h1>

                {error && (
                    <div role="alert" className="bg-red-900/50 border border-red-700 p-3 rounded-lg text-red-200 text-sm">
                        {error}
                    </div>
                )}

                <div>
                    <label htmlFor="username" className="block text-sm text-slate-400 mb-1">Username</label>
                    <input
                        id="username"
                        autoComplete="username"
                        value={username}
                        onChange={(e) => setUsername(e.target.value)}
                        className={inputClass}
                        required
                    />
                </div>
                <div>
                    <label htmlFor="password" className="block text-sm text-slate-400 mb-1">Password</label>
                    <input
                        id="password"
                        type="password"
                        autoComplete="current-password"
                        value={password}
                        onChange={(e) => setPassword(e.target.value)}
                        className={inputClass}
                        required
                    />
                </div>

                <button
                    type="submit"
                    disabled={loading}
                    className="w-full py-3 bg-indigo-600 hover:bg-indigo-700 disabled:opacity-50 rounded-lg font-semibold text-white transition"
                >
                    {loading ? 'Signing in...' : 'Sign in'}
                </button>
            </form>
        </div>
    )
}

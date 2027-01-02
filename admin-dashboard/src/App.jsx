import React from 'react'
import { Routes, Route, NavLink } from 'react-router-dom'
import { AuthProvider, useAuth } from './context/AuthContext'
import Login from './pages/Login'
import Dashboard from './pages/Dashboard'
import Upload from './pages/Upload'
import Transcoding from './pages/Transcoding'
import Library from './pages/Library'
import Title from './pages/Title'

function ProtectedRoute({ children }) {
    const { isAuthenticated } = useAuth()
    return isAuthenticated ? children : <Login />
}

function Sidebar() {
    const { logout, user } = useAuth()

    const linkClass = ({ isActive }) =>
        `flex items-center gap-3 px-4 py-3 rounded-lg transition-all ${isActive
            ? 'bg-indigo-600 text-white'
            : 'text-slate-400 hover:bg-slate-800 hover:text-white'
        }`

    return (
        <aside className="w-64 bg-slate-900 border-r border-slate-800 p-4 flex flex-col min-h-screen">
            <div className="mb-8">
                <h1 className="text-2xl font-bold text-white">🎬 Admin</h1>
                <p className="text-slate-500 text-sm">OTT Platform</p>
            </div>

            <nav className="space-y-2 flex-1">
                <NavLink to="/" className={linkClass}>
                    <span>📊</span> Dashboard
                </NavLink>
                <NavLink to="/upload" className={linkClass}>
                    <span>📤</span> Upload Content
                </NavLink>
                <NavLink to="/transcoding" className={linkClass}>
                    <span>🔄</span> Transcoding
                </NavLink>
                <NavLink to="/library" className={linkClass}>
                    <span>📚</span> Content Library
                </NavLink>
            </nav>

            <div className="border-t border-slate-800 pt-4 mt-4">
                {user && (
                    <div className="text-sm text-slate-400 mb-3 px-2">
                        👤 {user.username || 'Admin'}
                    </div>
                )}
                <button
                    onClick={logout}
                    className="w-full py-2 text-red-400 hover:bg-red-900/30 rounded transition"
                >
                    Logout
                </button>
            </div>
        </aside>
    )
}

function AdminLayout() {
    return (
        <div className="flex min-h-screen bg-slate-900">
            <Sidebar />
            <main className="flex-1 p-8 overflow-auto">
                <Routes>
                    <Route path="/" element={<Dashboard />} />
                    <Route path="/upload" element={<Upload />} />
                    <Route path="/transcoding" element={<Transcoding />} />
                    <Route path="/library" element={<Library />} />
                    <Route path="/title" element={<Title />} />
                </Routes>
            </main>
        </div>
    )
}

export default function App() {
    return (
        <AuthProvider>
            <ProtectedRoute>
                <AdminLayout />
            </ProtectedRoute>
        </AuthProvider>
    )
}

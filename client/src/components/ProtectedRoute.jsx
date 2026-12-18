import { useAuth } from '../context/AuthContext'

function ProtectedRoute({ children, fallback }) {
    const { member, loading, token } = useAuth()

    if (loading) return <div className="dashboard-loading">Checking secure session…</div>
    if (!member || !token) return fallback
    return children
}

export default ProtectedRoute

import { useState } from 'react'
import '../theme.css'
import LandingPage from '../pages/LandingPage'
import DashboardPage from '../pages/DashboardPage'
import DonatePage from '../pages/DonatePage'
import VolunteerPage from '../pages/VolunteerPage'
import CollectionPointsPage from '../pages/CollectionPointsPage'
import ShelterNeedsPage from '../pages/ShelterNeedsPage'
import ListingsPage from '../pages/ListingsPage'
import AppLayout from '../components/AppLayout'
import ProtectedRoute from '../components/ProtectedRoute'
import { useAuth } from '../context/AuthContext'

function App() {
    const { member, loading, logout } = useAuth()
    const [activePage, setActivePage] = useState('dashboard')
    const [demoMode, setDemoMode] = useState(localStorage.getItem('blanket-run-demo') === 'true')

    if (loading) return <div className="dashboard-loading">Checking secure session…</div>

    const enterDemo = () => {
        localStorage.setItem('blanket-run-demo', 'true')
        setDemoMode(true)
    }

    const handleLogout = async () => {
        localStorage.removeItem('blanket-run-demo')
        setDemoMode(false)
        if (member) await logout()
    }

    if (!member && !demoMode) {
        return <LandingPage onDemo={enterDemo} />
    }

    const visibleMember = member || {
        name: 'Demo Volunteer',
        role: 'Volunteer',
    }

    const pages = {
        dashboard: <DashboardPage member={visibleMember} onNavigate={setActivePage} />,
        donate: <DonatePage member={visibleMember} />,
        volunteer: <VolunteerPage member={visibleMember} />,
        points: <CollectionPointsPage />,
        shelters: <ShelterNeedsPage />,
        listings: <ListingsPage member={visibleMember} />,
    }

    const dashboard = (
        <AppLayout
            activePage={activePage}
            onNavigate={setActivePage}
            member={visibleMember}
            onLogout={handleLogout}
        >
            {pages[activePage] || pages.dashboard}
        </AppLayout>
    )

    return demoMode
        ? dashboard
        : <ProtectedRoute fallback={<LandingPage onDemo={enterDemo} />}>{dashboard}</ProtectedRoute>
}

export default App

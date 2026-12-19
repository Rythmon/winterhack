import { useEffect, useState } from 'react'
import '../theme.css'

function AppLayout({ activePage, onNavigate, member, onLogout, children }) {
    const [coins, setCoins] = useState(() => Number(localStorage.getItem('blanket-run-coins') || 0))

    useEffect(() => {
        const refreshCoins = () => setCoins(Number(localStorage.getItem('blanket-run-coins') || 0))
        window.addEventListener('blanket-run-coins-updated', refreshCoins)
        return () => window.removeEventListener('blanket-run-coins-updated', refreshCoins)
    }, [])

    const navItems = [
        ['dashboard', 'Overview'],
        ...(member.role === 'Donor' ? [['donate', 'List clothes']] : []),
        ['points', 'Collection points'],
        ['listings', 'Community listings'],
        ['shelters', 'Shelter needs'],
        ['volunteer', 'Wishmaster runs'],
    ]

    return (
        <div className="dashboard-shell">
            <aside className="dashboard-sidebar">
                <button className="dashboard-brand" onClick={() => onNavigate('dashboard')}><span>BR</span><strong>BLANKET RUN</strong></button>
                <nav>{navItems.map(([id, label]) => <button key={id} className={activePage === id ? 'side-link active' : 'side-link'} onClick={() => onNavigate(id)}>{label}</button>)}</nav>
                <button className="logout-button" onClick={onLogout}>Log out</button>
            </aside>
            <main className="dashboard-main">
                <header className="dashboard-header">
                    <p>BLANKET RUN / MEMBER AREA</p>
                    <div>
                        <strong>{member.name}</strong>
                        <small>{member.role}</small>
                    </div>
                    <div className="coin-balance">
                        <span>Coins: {coins}</span>
                    </div>
                </header>
                {children}
            </main>
        </div>
    )
}

export default AppLayout

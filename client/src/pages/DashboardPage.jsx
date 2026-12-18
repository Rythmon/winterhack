import { useEffect, useState } from 'react'
import { api } from '../api'

function DashboardPage({ member, onNavigate }) {
    const [dashboard, setDashboard] = useState(null)
    const [shelters, setShelters] = useState([])
    const [points, setPoints] = useState([])
    const [error, setError] = useState('')
    const [coins, setCoins] = useState(() => Number(localStorage.getItem('blanket-run-coins') || 0))

    useEffect(() => {
        Promise.all([api.getDashboard(), api.getShelters(), api.getCollectionPoints()])
            .then(([metrics, shelterData, pointData]) => { setDashboard(metrics); setShelters(shelterData); setPoints(pointData) })
            .catch((err) => setError(err.message))
    }, [])

    useEffect(() => {
        const refreshCoins = () => setCoins(Number(localStorage.getItem('blanket-run-coins') || 0))
        window.addEventListener('blanket-run-coins-updated', refreshCoins)
        return () => window.removeEventListener('blanket-run-coins-updated', refreshCoins)
    }, [])

    return (
        <section className="dashboard-content">
            <div className="page-heading"><div><p>WELCOME BACK</p><h1>Hello, {member.name}</h1></div><p>{member.role} dashboard</p></div>
            {error && <div className="alert">Could not load AWS data: {error}</div>}
            {dashboard && (
                <div className="metric-grid">
                    <Metric value={dashboard.totalDonated} label="Items donated" />
                    <Metric value={dashboard.totalAvailable} label="Available now" />
                    <Metric value={dashboard.totalInTransit} label="In transit" />
                    <Metric value={dashboard.openNeeds} label="Open needs" />
                    <Metric value={coins} label="Wishmaster coins" />
                </div>
            )}
            <div className="dashboard-grid">
                <article className="panel"><header className="panel-header"><h2>Shelter needs</h2><button onClick={() => onNavigate('shelters')}>View all</button></header>{shelters.slice(0, 5).map((shelter) => <button className="list-row" key={shelter.shelterId} onClick={() => onNavigate('shelters')}><span className="list-icon">S</span><span><strong>{shelter.name}</strong><small>{shelter.address}</small></span><span className="need-badge">Urgency {shelter.urgency}</span></button>)}</article>
                <article className="panel"><header className="panel-header"><h2>Collection points</h2><button onClick={() => onNavigate('points')}>View all</button></header>{points.slice(0, 5).map((point) => <button className="list-row" key={point.cpId} onClick={() => onNavigate('points')}><span className="list-icon">CP</span><span><strong>{point.name}</strong><small>{point.address}</small></span><span>→</span></button>)}</article>
            </div>
        </section>
    )
}

function Metric({ value, label }) { return <article className="metric-card"><span>{value ?? 0}</span><p>{label}</p></article> }
export default DashboardPage

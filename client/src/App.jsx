import { useEffect, useState } from 'react'
import { api } from './api'
import './styles.css'
import LoginLanding from './LoginLanding'

const ITEM_TYPES = ['BLANKET', 'JACKET_ADULT', 'SWEATER_KID', 'SHAWL']

const itemLabel = (value) => value?.replaceAll('_', ' ').toLowerCase().replace(/\b\w/g, (letter) => letter.toUpperCase())

function App() {
  const [activePage, setActivePage] = useState('dashboard')
  const [dashboard, setDashboard] = useState(null)
  const [collectionPoints, setCollectionPoints] = useState([])
  const [shelters, setShelters] = useState([])
  const [selectedPoint, setSelectedPoint] = useState(null)
  const [pointStock, setPointStock] = useState([])
  const [selectedShelter, setSelectedShelter] = useState(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')
  const [toast, setToast] = useState('')
  const [modal, setModal] = useState(null)
  const [isAuthenticated, setIsAuthenticated] = useState(() => localStorage.getItem('blanket-run-auth') === 'true')
  const [memberRole, setMemberRole] = useState(() => localStorage.getItem('blanket-run-role') || 'Volunteer')
  const [memberName, setMemberName] = useState(() => localStorage.getItem('blanket-run-name') || 'Volunteer')

  const loadOverview = async () => {
    setLoading(true)
    setError('')
    try {
      const [dashboardData, points, shelterData] = await Promise.all([
        api.getDashboard(),
        api.getCollectionPoints(),
        api.getShelters(),
      ])
      setDashboard(dashboardData)
      setCollectionPoints(points)
      setShelters(shelterData)
    } catch (err) {
      setError(err.message)
    } finally {
      setLoading(false)
    }
  }

  useEffect(() => {
    if (isAuthenticated) loadOverview()
  }, [isAuthenticated])

  const openCollectionPoint = async (point) => {
    setLoading(true)
    setError('')
    try {
      const [detail, stock] = await Promise.all([
        api.getCollectionPoint(point.cpId),
        api.getStock(point.cpId),
      ])
      setSelectedPoint(detail)
      setPointStock(stock)
      setActivePage('points')
    } catch (err) {
      setError(err.message)
    } finally {
      setLoading(false)
    }
  }

  const openShelter = async (shelter) => {
    setLoading(true)
    setError('')
    try {
      setSelectedShelter(await api.getShelter(shelter.shelterId))
      setActivePage('shelters')
    } catch (err) {
      setError(err.message)
    } finally {
      setLoading(false)
    }
  }

  const notify = (message) => {
    setToast(message)
    window.setTimeout(() => setToast(''), 3500)
  }

  const submitDonation = async (event) => {
    event.preventDefault()
    const form = new FormData(event.currentTarget)
    try {
      await api.addDonation(selectedPoint.cpId, {
        itemType: form.get('itemType'),
        qty: Number(form.get('qty')),
        note: form.get('note') || '',
      })
      setModal(null)
      notify('Donation recorded')
      await openCollectionPoint(selectedPoint)
      await loadOverview()
    } catch (err) {
      notify(err.message)
    }
  }

  const submitNeed = async (event) => {
    event.preventDefault()
    const form = new FormData(event.currentTarget)
    const request = selectedShelter.requests?.find((item) => item.itemType === form.get('itemType'))
    try {
      await api.upsertShelterRequest(selectedShelter.shelterId, {
        itemType: form.get('itemType'),
        needed: Number(form.get('needed')),
        ...(request ? { expectedVersion: request.version } : {}),
      })
      setModal(null)
      notify('Shelter need updated')
      await openShelter(selectedShelter)
      await loadOverview()
    } catch (err) {
      notify(err.message)
    }
  }

  const pageTitle = {
    dashboard: 'Overview',
    points: 'Collection points',
    shelters: 'Shelter needs',
  }[activePage]

  if (!isAuthenticated) {
    return (
      <LoginLanding
        onLogin={(name, role) => {
          localStorage.setItem('blanket-run-auth', 'true')
          localStorage.setItem('blanket-run-name', name)
          localStorage.setItem('blanket-run-role', role)
          setMemberName(name)
          setMemberRole(role)
          setIsAuthenticated(true)
        }}
      />
    )
  }

  return (
    <div className="app-shell">
      <aside className="sidebar">
        <button className="brand" onClick={() => setActivePage('dashboard')}>
          <span className="brand-mark">BR</span>
          <span><strong>Blanket Run</strong><small>Volunteer network</small></span>
        </button>
        <nav>
          <button className={activePage === 'dashboard' ? 'nav-item active' : 'nav-item'} onClick={() => setActivePage('dashboard')}><span>⌂</span> Overview</button>
          <button className={activePage === 'points' ? 'nav-item active' : 'nav-item'} onClick={() => setActivePage('points')}><span>▦</span> Collection points</button>
          <button className={activePage === 'shelters' ? 'nav-item active' : 'nav-item'} onClick={() => setActivePage('shelters')}><span>♡</span> Shelter needs</button>
          {memberRole === 'Donor' && <button className={activePage === 'donate' ? 'nav-item active' : 'nav-item'} onClick={() => setActivePage('donate')}><span>＋</span> List clothes</button>}
          {memberRole === 'Volunteer' && <button className={activePage === 'tasks' ? 'nav-item active' : 'nav-item'} onClick={() => setActivePage('tasks')}><span>✓</span> Volunteer tasks</button>}
        </nav>
        <div className="sidebar-footer"><span className="status-dot"></span><span>API connected</span></div>
      </aside>

      <main>
        <header className="topbar">
          <div><p className="eyebrow">BLANKET RUN / {pageTitle.toUpperCase()}</p><h1>{pageTitle}</h1></div>
          <button className="profile" type="button"><span>VL</span><span><strong>Volunteer</strong><small>Coordinator</small></span></button>
        </header>

        {error && <div className="error-banner"><strong>Could not load data</strong><span>{error}</span><button onClick={loadOverview}>Retry</button></div>}
        {loading && !dashboard ? <div className="loading">Loading Blanket Run…</div> : null}

        {activePage === 'dashboard' && dashboard && (
          <section className="content">
            <div className="metric-grid">
              <Metric label="Donations" value={dashboard.totalDonated} detail="Total items received" tone="green" />
              <Metric label="Available" value={dashboard.totalAvailable} detail="Ready for pickup" tone="blue" />
              <Metric label="In transit" value={dashboard.totalInTransit} detail="Items on the road" tone="amber" />
              <Metric label="Delivered" value={dashboard.totalDelivered} detail="Items at shelters" tone="purple" />
            </div>

            <div className="dashboard-grid">
              <Panel title="Shelter needs" action={<button className="text-button" onClick={() => setActivePage('shelters')}>View all →</button>}>
                <div className="need-list">
                  {shelters.slice(0, 4).map((shelter) => {
                    const openRequests = shelter.requests?.filter((request) => request.status !== 'CLOSED') || []
                    const remaining = openRequests.reduce((sum, request) => sum + (request.remainingNeed || 0), 0)
                    return (
                      <button className="list-row" key={shelter.shelterId} onClick={() => openShelter(shelter)}>
                        <span className="row-icon shelter-icon">⌂</span>
                        <span className="row-copy"><strong>{shelter.name}</strong><small>{shelter.address}</small></span>
                        <span className={remaining > 0 ? 'count-pill urgent' : 'count-pill'}>{remaining} needed</span>
                      </button>
                    )
                  })}
                  {!shelters.length && <EmptyState text="No shelter requests yet" />}
                </div>
              </Panel>

              <Panel title="Collection activity">
                <div className="point-list">
                  {collectionPoints.slice(0, 4).map((point) => (
                    <button className="list-row" key={point.cpId} onClick={() => openCollectionPoint(point)}>
                      <span className="row-icon point-icon">▦</span>
                      <span className="row-copy"><strong>{point.name}</strong><small>{Object.values(point.stockSummary || {}).reduce((sum, qty) => sum + qty, 0)} items available</small></span>
                      <span className="arrow">→</span>
                    </button>
                  ))}
                  {!collectionPoints.length && <EmptyState text="No collection points yet" />}
                </div>
              </Panel>
            </div>
          </section>
        )}

        {activePage === 'points' && (
          <section className="content split-layout">
            <div className="point-directory">
              <Panel title="Collection points">
                {collectionPoints.map((point) => (
                  <button className={selectedPoint?.cpId === point.cpId ? 'directory-row selected' : 'directory-row'} key={point.cpId} onClick={() => openCollectionPoint(point)}>
                    <span className="row-icon point-icon">▦</span>
                    <span className="row-copy"><strong>{point.name}</strong><small>{point.address}</small></span>
                    <span className="arrow">→</span>
                  </button>
                ))}
              </Panel>
            </div>
            {selectedPoint ? (
              <div className="detail-column">
                <div className="detail-heading">
                  <div><p className="eyebrow">COLLECTION POINT</p><h2>{selectedPoint.name}</h2><p>{selectedPoint.address}</p></div>
                  <button className="primary-button" onClick={() => setModal({ type: 'donation' })}>+ Record donation</button>
                </div>
                <Panel title="Current stock">
                  {pointStock.map((stock) => (
                    <div className="stock-row" key={stock.itemType}>
                      <span className="stock-name"><span className="item-dot"></span>{itemLabel(stock.itemType)}</span>
                      <div className="stock-bars"><span style={{ width: `${Math.max(8, (stock.available / Math.max(stock.totalDonated, 1)) * 100)}%` }}></span></div>
                      <span><strong>{stock.available}</strong> available</span>
                      <small>v{stock.version}</small>
                    </div>
                  ))}
                  {!pointStock.length && <EmptyState text="No stock recorded" />}
                </Panel>
              </div>
            ) : <Panel title="Select a collection point"><EmptyState text="Choose a point to inspect its inventory" /></Panel>}
          </section>
        )}

        {activePage === 'shelters' && (
          <section className="content split-layout">
            <div className="point-directory">
              <Panel title="Shelters">
                {shelters.map((shelter) => (
                  <button className={selectedShelter?.shelterId === shelter.shelterId ? 'directory-row selected' : 'directory-row'} key={shelter.shelterId} onClick={() => openShelter(shelter)}>
                    <span className="row-icon shelter-icon">⌂</span>
                    <span className="row-copy"><strong>{shelter.name}</strong><small>{shelter.address}</small></span>
                    <span className="count-pill">Urgency {shelter.urgency}</span>
                  </button>
                ))}
              </Panel>
            </div>
            {selectedShelter ? (
              <div className="detail-column">
                <div className="detail-heading">
                  <div><p className="eyebrow">SHELTER</p><h2>{selectedShelter.name}</h2><p>{selectedShelter.address} · {selectedShelter.contact}</p></div>
                  <button className="primary-button" onClick={() => setModal({ type: 'need' })}>+ Update need</button>
                </div>
                <Panel title="Active requests">
                  {selectedShelter.requests?.map((request) => (
                    <div className="request-row" key={request.itemType}>
                      <span className="request-icon">◇</span>
                      <span className="row-copy"><strong>{itemLabel(request.itemType)}</strong><small>{request.status} · version {request.version}</small></span>
                      <div className="request-numbers"><span><strong>{request.remainingNeed}</strong> remaining</span><span>{request.inTransit} in transit</span></div>
                    </div>
                  ))}
                  {!selectedShelter.requests?.length && <EmptyState text="No needs requested" />}
                </Panel>
              </div>
            ) : <Panel title="Select a shelter"><EmptyState text="Choose a shelter to inspect and update its requests" /></Panel>}
          </section>
        )}

        {modal?.type === 'donation' && (
          <Modal title="Record a donation" onClose={() => setModal(null)}>
            <form onSubmit={submitDonation}>
              <label>Item type<select name="itemType">{ITEM_TYPES.map((item) => <option key={item}>{item}</option>)}</select></label>
              <label>Quantity<input name="qty" type="number" min="1" defaultValue="1" required /></label>
              <label>Note <small>(optional)</small><textarea name="note" maxLength="200" placeholder="Condition, bundle details…" /></label>
              <div className="modal-actions"><button type="button" className="secondary-button" onClick={() => setModal(null)}>Cancel</button><button className="primary-button">Record donation</button></div>
            </form>
          </Modal>
        )}

        {modal?.type === 'need' && (
          <Modal title="Update shelter need" onClose={() => setModal(null)}>
            <form onSubmit={submitNeed}>
              <label>Item type<select name="itemType">{ITEM_TYPES.map((item) => <option key={item}>{item}</option>)}</select></label>
              <label>Total needed<input name="needed" type="number" min="0" defaultValue="10" required /></label>
              <p className="concurrency-note">The request includes the shelter record's current version so conflicting changes are rejected instead of overwritten.</p>
              <div className="modal-actions"><button type="button" className="secondary-button" onClick={() => setModal(null)}>Cancel</button><button className="primary-button">Update need</button></div>
            </form>
          </Modal>
        )}
      </main>
      {toast && <div className="toast">{toast}</div>}
    </div>
  )
}

function Metric({ label, value, detail, tone }) {
  return <article className="metric-card"><span className={`metric-icon ${tone}`}>↗</span><div><p>{label}</p><strong>{value ?? 0}</strong><small>{detail}</small></div></article>
}

function Panel({ title, action, children }) {
  return <article className="panel"><header><h3>{title}</h3>{action}</header><div>{children}</div></article>
}

function Modal({ title, onClose, children }) {
  return <div className="modal-backdrop" onMouseDown={(event) => event.target === event.currentTarget && onClose()}><div className="modal"><header><h2>{title}</h2><button type="button" onClick={onClose}>×</button></header>{children}</div></div>
}

function EmptyState({ text }) {
  return <div className="empty-state"><span>○</span><p>{text}</p></div>
}

export default App

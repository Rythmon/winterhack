import { useEffect, useState } from 'react'
import { api } from '../api'

function CollectionPointsPage() {
    const [points, setPoints] = useState([])
    const [selected, setSelected] = useState(null)
    const [stock, setStock] = useState([])

    useEffect(() => { api.getCollectionPoints().then(setPoints).catch(() => setPoints([])) }, [])
    const selectPoint = async (point) => {
        setSelected(point)
        try { setStock(await api.getStock(point.cpId)) } catch { setStock([]) }
    }

    return <section className="dashboard-content"><div className="page-heading"><div><p>NETWORK</p><h1>Collection points</h1></div></div><div className="split-page"><aside className="selection-list">{points.map((point) => <button key={point.cpId} className={selected?.cpId === point.cpId ? 'selection-button active' : 'selection-button'} onClick={() => selectPoint(point)}><strong>{point.name}</strong><small>{point.address}</small></button>)}</aside>{selected ? <article className="detail-card"><h2>{selected.name}</h2><p>{selected.address}</p><h3>Stock</h3>{stock.map((item) => <div className="stock-row" key={item.itemType}><span>{item.itemType.replaceAll('_', ' ')}</span><span>{item.available} available</span><span>{item.reserved} reserved</span></div>)}{!stock.length && <div className="empty">No stock data available.</div>}</article> : <article className="detail-card"><div className="empty">Select a collection point.</div></article>}</div></section>
}

export default CollectionPointsPage

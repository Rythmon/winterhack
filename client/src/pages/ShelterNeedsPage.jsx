import { useEffect, useState } from 'react'
import { api } from '../api'

function ShelterNeedsPage() {
    const [shelters, setShelters] = useState([])
    const [selected, setSelected] = useState(null)

    useEffect(() => {
        api.getShelters()
            .then((data) => {
                setShelters(data)
                setSelected(data[0] || null)
            })
            .catch(() => setShelters([]))
    }, [])

    const selectShelter = async (shelter) => {
        try {
            setSelected(await api.getShelter(shelter.shelterId))
        } catch {
            setSelected(shelter)
        }
    }

    return (
        <section className="dashboard-content">
            <div className="page-heading">
                <div>
                    <p>NETWORK</p>
                    <h1>Shelter needs</h1>
                </div>
            </div>

            <div className="split-page">
                <aside className="selection-list">
                    {shelters.map((shelter) => (
                        <button
                            key={shelter.shelterId}
                            className={selected?.shelterId === shelter.shelterId ? 'selection-button active' : 'selection-button'}
                            onClick={() => selectShelter(shelter)}
                        >
                            <strong>{shelter.name}</strong>
                            <small>{shelter.address}</small>
                        </button>
                    ))}
                </aside>

                {selected ? (
                    <article className="detail-card">
                        <h2>{selected.name}</h2>
                        <p>{selected.address} · {selected.contact}</p>

                        {(selected.requests || []).map((request) => (
                            <div className="stock-row" key={request.itemType}>
                                <span>{request.itemType.replaceAll('_', ' ')}</span>
                                <span>{request.remainingNeed} remaining</span>
                                <span>{request.inTransit} in transit</span>
                            </div>
                        ))}

                        {!selected.requests?.length && (
                            <div className="empty">No active requests.</div>
                        )}
                    </article>
                ) : (
                    <article className="detail-card">
                        <div className="empty">Select a shelter.</div>
                    </article>
                )}
            </div>
        </section>
    )
}

export default ShelterNeedsPage

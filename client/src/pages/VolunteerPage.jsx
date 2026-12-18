import { useEffect, useState } from 'react'
import { api } from '../api'
import { addActivity } from '../utils/activity'

const getStoredList = (key) => {
    try {
        return JSON.parse(localStorage.getItem(key) || '[]')
    } catch {
        return []
    }
}

function VolunteerPage({ member }) {
    const [tasks, setTasks] = useState([])
    const [claimed, setClaimed] = useState(() => getStoredList('blanket-run-tasks'))
    const [completed, setCompleted] = useState(() => getStoredList('blanket-run-completed-tasks'))
    const [coins, setCoins] = useState(() => Number(localStorage.getItem('blanket-run-coins') || 0))
    const [error, setError] = useState('')

    useEffect(() => {
        Promise.all([api.getShelters(), api.getCollectionPoints()])
            .then(([shelters, points]) => {
                const shelterTasks = shelters.flatMap((shelter) =>
                    (shelter.requests || [])
                        .filter((request) => request.remainingNeed > 0)
                        .map((request) => ({
                            id: `need-${request.itemType}-${shelter.shelterId}`,
                            item: request.itemType,
                            quantity: request.remainingNeed,
                            pickup: points[0]?.name || 'Nearest collection point',
                            pickupAddress: points[0]?.address || 'Collection point address',
                            destination: shelter.name,
                            destinationAddress: shelter.address,
                            reward: 50,
                        })),
                )

                const memberListings = getStoredList('blanket-run-listings')
                    .filter((listing) => listing.type === 'clothes')
                    .map((listing) => ({
                        id: `listing-${listing.id}`,
                        item: listing.itemType,
                        quantity: listing.quantity,
                        pickup: listing.title,
                        pickupAddress: listing.address,
                        destination: 'Nearby shelter need',
                        destinationAddress: 'Select from active shelter requests',
                        reward: 50 + listing.quantity * 5,
                    }))

                setTasks([...memberListings, ...shelterTasks])
            })
            .catch((err) => setError(err.message))
    }, [])

    const claimTask = (task) => {
        const next = [...claimed, task.id]
        setClaimed(next)
        localStorage.setItem('blanket-run-tasks', JSON.stringify(next))
        addActivity({
            person: member?.name || 'Active member',
            icon: 'W',
            message: `Claimed a Wishmaster run: ${task.quantity} ${task.item.replaceAll('_', ' ').toLowerCase()} items`,
        })
    }

    const releaseTask = (task) => {
        const next = claimed.filter((id) => id !== task.id)
        setClaimed(next)
        localStorage.setItem('blanket-run-tasks', JSON.stringify(next))
    }

    const completeTask = (task) => {
        const nextClaimed = claimed.filter((id) => id !== task.id)
        const nextCompleted = [...completed, task.id]
        const nextCoins = coins + task.reward

        setClaimed(nextClaimed)
        setCompleted(nextCompleted)
        setCoins(nextCoins)
        localStorage.setItem('blanket-run-tasks', JSON.stringify(nextClaimed))
        localStorage.setItem('blanket-run-completed-tasks', JSON.stringify(nextCompleted))
        localStorage.setItem('blanket-run-coins', String(nextCoins))
        window.dispatchEvent(new Event('blanket-run-coins-updated'))

        addActivity({
            person: member?.name || 'Active member',
            icon: '✓',
            message: `Delivered ${task.quantity} ${task.item.replaceAll('_', ' ').toLowerCase()} items to ${task.destination} and earned ${task.reward} coins`,
        })
    }

    return (
        <section className="dashboard-content">
            <div className="page-heading">
                <div><p>WISHMASTER</p><h1>Available pickup runs</h1></div>
                <div className="wishmaster-balance"><span>COINS</span><strong>{coins}</strong></div>
            </div>

            {error && <div className="alert">Could not load available runs: {error}</div>}

            <div className="task-summary">
                <span><strong>{claimed.length}</strong> claimed</span>
                <span><strong>{completed.length}</strong> completed</span>
                <span><strong>{tasks.length}</strong> available</span>
            </div>

            <div className="task-grid">
                {tasks.map((task) => {
                    const isClaimed = claimed.includes(task.id)
                    const isCompleted = completed.includes(task.id)

                    return (
                        <article className="task-card wishmaster-card" key={task.id}>
                            <header>
                                <span>{task.item.replaceAll('_', ' ')}</span>
                                <strong>+{task.reward} coins</strong>
                            </header>
                            <p className="run-route"><strong>{task.quantity} items</strong> pickup → shelter</p>
                            <h2>{task.pickup}</h2>
                            <p>{task.pickupAddress}</p>
                            <div className="run-arrow">↓</div>
                            <h3>{task.destination}</h3>
                            <p>{task.destinationAddress}</p>
                            {isCompleted ? (
                                <button className="claimed" type="button" disabled>Run completed</button>
                            ) : isClaimed ? (
                                <div className="task-actions">
                                    <button type="button" onClick={() => completeTask(task)}>Mark delivered</button>
                                    <button className="release-button" type="button" onClick={() => releaseTask(task)}>Release</button>
                                </div>
                            ) : (
                                <button type="button" onClick={() => claimTask(task)}>Become Wishmaster</button>
                            )}
                        </article>
                    )
                })}
            </div>

            {!tasks.length && <div className="empty">No open pickup runs are available.</div>}
        </section>
    )
}

export default VolunteerPage

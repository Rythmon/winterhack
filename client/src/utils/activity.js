export const ACTIVITY_STORAGE_KEY = 'blanket-run-activities'

export function getActivities() {
    try {
        return JSON.parse(localStorage.getItem(ACTIVITY_STORAGE_KEY) || '[]')
    } catch {
        return []
    }
}

export function addActivity(activity) {
    const next = [
        {
            id: crypto.randomUUID?.() || String(Date.now()),
            createdAt: new Date().toISOString(),
            ...activity,
        },
        ...getActivities(),
    ].slice(0, 100)

    localStorage.setItem(ACTIVITY_STORAGE_KEY, JSON.stringify(next))
    window.dispatchEvent(new Event('blanket-run-activity-updated'))
}

export function getTodayActivities() {
    const today = new Date().toISOString().slice(0, 10)
    return getActivities().filter((activity) => activity.createdAt?.slice(0, 10) === today)
}

export function formatActivityTime(value) {
    if (!value) return 'Today'
    const date = new Date(value)
    if (Number.isNaN(date.getTime())) return 'Today'

    return date.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })
}

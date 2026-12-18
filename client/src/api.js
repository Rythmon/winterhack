import { fetchAuthSession } from 'aws-amplify/auth'

const API_BASE_URL = (import.meta.env.VITE_API_BASE_URL || '').replace(/\/$/, '')

async function request(path, options = {}) {
    let authorization = ''

    try {
        const session = await fetchAuthSession()
        const idToken = session.tokens?.idToken?.toString()
        if (idToken) authorization = `Bearer ${idToken}`
    } catch {
        // The backend will reject the request if no valid session exists.
    }

    const response = await fetch(`${API_BASE_URL}${path}`, {
        ...options,
        headers: {
            'Content-Type': 'application/json',
            ...(authorization ? { Authorization: authorization } : {}),
            ...(options.headers || {}),
        },
    })

    if (!response.ok) {
        let message = `Request failed (${response.status})`
        try {
            const body = await response.json()
            message = body.message || body.error || message
        } catch {
            // Keep the HTTP status fallback.
        }
        throw new Error(message)
    }

    if (response.status === 204) return null
    return response.json()
}

export const api = {
    getDashboard: () => request('/dashboard'),
    getCollectionPoints: () => request('/collection-points'),
    getCollectionPoint: (cpId) => request(`/collection-points/${encodeURIComponent(cpId)}`),
    getStock: (cpId) => request(`/collection-points/${encodeURIComponent(cpId)}/stock`),
    addDonation: (cpId, donation) =>
        request(`/collection-points/${encodeURIComponent(cpId)}/donations`, {
            method: 'POST',
            body: JSON.stringify(donation),
        }),
    getShelters: () => request('/shelters'),
    getShelter: (shelterId) => request(`/shelters/${encodeURIComponent(shelterId)}`),
    upsertShelterRequest: (shelterId, update) =>
        request(`/shelters/${encodeURIComponent(shelterId)}/requests`, {
            method: 'PUT',
            body: JSON.stringify(update),
        }),
}

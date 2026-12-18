export function decodeJwt(token) {
    if (!token) return null

    try {
        const payload = token.split('.')[1]
        if (!payload) return null

        const normalized = payload.replace(/-/g, '+').replace(/_/g, '/')
        const decoded = atob(normalized + '='.repeat((4 - normalized.length % 4) % 4))
        return JSON.parse(decoded)
    } catch {
        return null
    }
}

export function isJwtValid(token) {
    const payload = decodeJwt(token)
    if (!payload?.exp) return false
    return payload.exp * 1000 > Date.now()
}

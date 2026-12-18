import { createContext, useContext, useEffect, useState } from 'react'
import { Amplify } from 'aws-amplify'
import { fetchAuthSession, getCurrentUser, signIn, signOut } from 'aws-amplify/auth'
import { decodeJwt, isJwtValid } from '../utils/jwt'

const userPoolId = import.meta.env.VITE_COGNITO_USER_POOL_ID
const userPoolClientId = import.meta.env.VITE_COGNITO_USER_POOL_CLIENT_ID

if (userPoolId && userPoolClientId) {
    Amplify.configure({
        Auth: {
            Cognito: {
                userPoolId,
                userPoolClientId,
                loginWith: { email: true },
            },
        },
    })
}

const AuthContext = createContext(null)

export function AuthProvider({ children }) {
    const [loading, setLoading] = useState(true)
    const [member, setMember] = useState(null)
    const [token, setToken] = useState(null)

    const restoreSession = async () => {
        if (!userPoolId || !userPoolClientId) {
            setLoading(false)
            return
        }

        try {
            const session = await fetchAuthSession()
            const idToken = session.tokens?.idToken?.toString()

            if (!isJwtValid(idToken)) {
                setMember(null)
                setToken(null)
                return
            }

            const currentUser = await getCurrentUser()
            const payload = decodeJwt(idToken)
            setToken(idToken)
            setMember({
                name: payload?.name || payload?.email || currentUser.username,
                email: payload?.email,
                role: payload?.['custom:role'] || 'Volunteer',
                groups: payload?.['cognito:groups'] || [],
            })
        } catch {
            setMember(null)
            setToken(null)
        } finally {
            setLoading(false)
        }
    }

    useEffect(() => {
        restoreSession()
    }, [])

    const login = async (email, password) => {
        if (!userPoolId || !userPoolClientId) {
            throw new Error('Cognito is not configured. Add the Cognito environment variables.')
        }

        await signIn({ username: email, password })
        await restoreSession()
    }

    const logout = async () => {
        await signOut()
        setMember(null)
        setToken(null)
    }

    return (
        <AuthContext.Provider value={{ member, token, loading, login, logout }}>
            {children}
        </AuthContext.Provider>
    )
}

export function useAuth() {
    const context = useContext(AuthContext)
    if (!context) throw new Error('useAuth must be used inside AuthProvider')
    return context
}

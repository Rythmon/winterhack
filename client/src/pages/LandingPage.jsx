import { useState } from 'react'
import { useAuth } from '../context/AuthContext'
import '../landing.css'

function LandingPage({ onDemo }) {
    const { login } = useAuth()
    const [email, setEmail] = useState('')
    const [password, setPassword] = useState('')
    const [error, setError] = useState('')
    const [submitting, setSubmitting] = useState(false)

    const submit = async (event) => {
        event.preventDefault()
        setError('')
        setSubmitting(true)

        try {
            await login(email.trim(), password)
        } catch (err) {
            setError(err.message || 'Unable to sign in')
        } finally {
            setSubmitting(false)
        }
    }

    return (
        <main className="landing">
            <header className="landing-header">
                <button className="landing-brand" type="button"><span>BR</span><strong>BLANKET RUN</strong></button>
                <div className="landing-actions"><a href="#mission">Our mission</a><button onClick={() => document.querySelector('#login-card')?.scrollIntoView({ behavior: 'smooth' })}>Log in</button></div>
            </header>

            <section className="landing-hero">
                <div className="hero-copy">
                    <p className="kicker">Community care, delivered</p>
                    <h1>Warm clothes.<br /><em>Short journeys.</em></h1>
                    <p className="hero-lead">Turn an unused blanket or jacket into a warm delivery for someone nearby.</p>
                    <div className="hero-buttons"><button className="button-dark" onClick={() => document.querySelector('#login-card')?.scrollIntoView({ behavior: 'smooth' })}>Get involved</button><a className="button-light" href="#mission">How it works</a></div>
                </div>
                <div className="hero-visual" aria-label="Blanket Run illustration">
                    <div className="route-line"></div>
                    <div className="visual-card visual-card-one"><span>01</span><strong>List clothes</strong><small>At home or in a car</small></div>
                    <div className="visual-card visual-card-two"><span>02</span><strong>Claim a pickup</strong><small>Close to you</small></div>
                    <div className="visual-card visual-card-three"><span>03</span><strong>Deliver warmth</strong><small>Direct to a shelter</small></div>
                </div>
            </section>

            <section className="mission-strip" id="mission">
                <p>One network.<br />Three simple steps.</p>
                <article><span>01</span><div><strong>DONATE</strong><p>Tell us what clothes you have and where to collect them.</p></div></article>
                <article><span>02</span><div><strong>CONNECT</strong><p>Volunteers match available donations with shelter needs.</p></div></article>
                <article><span>03</span><div><strong>DELIVER</strong><p>Warm items reach people who need them, without the waste.</p></div></article>
            </section>

            <section className="login-section" id="login-card">
                <div><p className="kicker">Secure member access</p><h2>Sign in to continue.</h2></div>
                <form onSubmit={submit}>
                    <label>Email<input type="email" value={email} onChange={(event) => setEmail(event.target.value)} placeholder="you@example.com" required /></label>
                    <label>Password<input type="password" value={password} onChange={(event) => setPassword(event.target.value)} placeholder="Your password" required /></label>
                    {error && <p className="auth-error">{error}</p>}
                    <button className="button-dark login-button" type="submit" disabled={submitting}>{submitting ? 'Signing in…' : 'Sign in securely →'}</button>
                    {onDemo && <button className="button-light demo-button" type="button" onClick={onDemo}>Continue with temporary demo</button>}
                </form>
            </section>
        </main>
    )
}

export default LandingPage

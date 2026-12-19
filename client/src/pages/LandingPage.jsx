import { useState } from 'react';
import { useAuth } from '../context/AuthContext';
import { Banner, BrandMark, Icon } from '../ui.jsx';
import '../theme.css';
import '../landing.css';

const STEPS = [
  {
    num: '01',
    icon: 'plus',
    title: 'Donate at a nearby hub',
    body: 'Drop off blankets, jackets, sweaters, or shawls and log them to a collection point.',
  },
  {
    num: '02',
    icon: 'route',
    title: 'Match & approve runs',
    body: 'Volunteers request nearby shelter routes ranked by urgency; managers confirm stock.',
  },
  {
    num: '03',
    icon: 'building',
    title: 'Deliver warmth',
    body: 'Track every bundle from hub pickup to shelter delivery with live DynamoDB updates.',
  },
];

export default function LandingPage({ onDemo }) {
  const { login } = useAuth();
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState('');
  const [submitting, setSubmitting] = useState(false);

  const submit = async (event) => {
    event.preventDefault();
    setError('');
    setSubmitting(true);
    try {
      await login(email.trim(), password);
    } catch (err) {
      setError(err.message || 'Unable to sign in');
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="land">
      <header className="land-header">
        <div className="land-header-inner">
          <div className="land-brand">
            <BrandMark size={26} />
            <span>
              <strong>Blanket Run</strong>
              <small>Winter relief logistics</small>
            </span>
          </div>
          <nav className="land-nav" aria-label="Landing">
            <a href="#how-it-works">How it works</a>
            <button
              type="button"
              className="btn btn--sm btn--ink"
              onClick={() => document.querySelector('#login-card')?.scrollIntoView({ behavior: 'smooth' })}
            >
              Sign in
            </button>
          </nav>
        </div>
      </header>

      <main className="land-main">
        <section className="land-hero">
          <div className="land-copy">
            <div className="eyebrow">Community care, coordinated</div>
            <h1 className="land-title">
              Warm clothes. <em>Short journeys.</em>
            </h1>
            <p className="land-lede">
              Connect donated blankets and winter wear from local collection hubs to shelters that need them most—without waste or guesswork.
            </p>

            <div className="land-steps" id="how-it-works">
              {STEPS.map((s) => (
                <article key={s.num} className="land-step">
                  <div className="land-step-head">
                    <span className="mono land-step-num">{s.num}</span>
                    <Icon name={s.icon} size={16} />
                    <strong>{s.title}</strong>
                  </div>
                  <p>{s.body}</p>
                </article>
              ))}
            </div>
          </div>

          <section className="panel land-card" id="login-card" aria-labelledby="login-heading">
            <div className="panel-head">
              <div>
                <div className="eyebrow" style={{ marginBottom: 2 }}>Member access</div>
                <h2 className="panel-title" id="login-heading">Sign in to Blanket Run</h2>
              </div>
              <Icon name="user" size={18} />
            </div>

            <form className="panel-body form" onSubmit={submit}>
              {error && (
                <Banner kind="err" onClose={() => setError('')}>
                  {error}
                </Banner>
              )}

              <div className="field">
                <label className="label" htmlFor="login-email">Email</label>
                <input
                  id="login-email"
                  className="input"
                  type="email"
                  value={email}
                  onChange={(e) => setEmail(e.target.value)}
                  placeholder="you@example.com"
                  autoComplete="email"
                  required
                />
              </div>

              <div className="field">
                <label className="label" htmlFor="login-password">Password</label>
                <input
                  id="login-password"
                  className="input"
                  type="password"
                  value={password}
                  onChange={(e) => setPassword(e.target.value)}
                  placeholder="Enter your password"
                  autoComplete="current-password"
                  required
                />
              </div>

              <button className="btn btn--primary btn--block" type="submit" disabled={submitting}>
                {submitting ? 'Signing in\u2026' : 'Sign in securely'}
                {!submitting && <Icon name="arrow" size={15} />}
              </button>

              {onDemo && (
                <div className="land-demo">
                  <div className="land-divider"><span>or</span></div>
                  <button className="btn btn--block" type="button" onClick={onDemo}>
                    Continue with temporary demo
                  </button>
                  <p className="hint" style={{ textAlign: 'center', marginTop: 8 }}>
                    Preview Donor, Volunteer, and Inventory Manager views
                  </p>
                </div>
              )}
            </form>
          </section>
        </section>
      </main>
    </div>
  );
}

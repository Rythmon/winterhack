import { useState } from 'react';
import { useAuth } from '../context/AuthContext';
import { Banner, BrandMark, Icon } from '../ui.jsx';
import '../theme.css';
import '../landing.css';

const STEPS = [
  {
    num: '01',
    icon: 'plus',
    title: 'Donate',
    body: 'Drop off blankets or jackets at a nearby hub.',
  },
  {
    num: '02',
    icon: 'route',
    title: 'Match',
    body: 'Volunteers claim urgent routes ranked by distance.',
  },
  {
    num: '03',
    icon: 'building',
    title: 'Deliver',
    body: 'Shelters receive stock with live tracking.',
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
          <div className="land-nav">
            <span className="pill pill--ok">Live network · ap-southeast-2</span>
          </div>
        </div>
      </header>

      <main className="land-main">
        <section className="land-hero">
          <div className="land-copy">
            <p className="eyebrow">Community care, coordinated</p>
            <h1 className="land-title">
              Warm clothes.<br />
              <em>Short journeys.</em>
            </h1>
            <p className="land-lede">
              Connect donated blankets and winter wear from local collection hubs to shelters that need them most—without waste or guesswork.
            </p>

            <div className="land-steps" id="how-it-works">
              {STEPS.map((s) => (
                <article key={s.num} className="land-step">
                  <div className="land-step-top">
                    <span className="mono land-step-num">{s.num}</span>
                    <Icon name={s.icon} size={15} />
                  </div>
                  <h3>{s.title}</h3>
                  <p>{s.body}</p>
                </article>
              ))}
            </div>
          </div>

          <section className="panel land-card" id="login-card" aria-labelledby="login-heading">
            <div className="land-card-head">
              <div>
                <p className="eyebrow">Member access</p>
                <h2 className="land-card-title" id="login-heading">Sign in to continue</h2>
              </div>
              <Icon name="user" size={18} />
            </div>

            <form className="land-form" onSubmit={submit}>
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
                  <p className="land-demo-hint">
                    Preview Donor, Volunteer, and Inventory Manager views
                  </p>
                </div>
              )}
            </form>
          </section>
        </section>
      </main>

      <footer className="land-footer">
        <span>Blanket Run · Winter relief logistics</span>
        <span>Donate · Match · Deliver</span>
      </footer>
    </div>
  );
}

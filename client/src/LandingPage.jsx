import { useState } from 'react';
import './landing.css';
import { Banner, BrandMark, Icon } from './ui.jsx';
import { localTestEnabled } from './localTestSession.js';

const ROLE_INFO = [
  { value: 'DONOR', icon: 'plus', name: 'Donor', text: 'Log what you are dropping off at the hub nearest you, then follow it until it reaches a shelter.' },
  { value: 'VOLUNTEER', icon: 'pin', name: 'Volunteer', text: 'See runs close to you, request one, and mark each step as you pick up and deliver.' },
  { value: 'INVENTORY_MANAGER', icon: 'warehouse', name: 'Inventory manager', text: 'Confirm donations, approve volunteer runs and keep every shelter\u2019s needs current.' },
];

const LOCAL_ACCOUNTS = [
  { label: 'Donor', email: 'donor@local', password: 'test' },
  { label: 'Volunteer', email: 'volunteer@local', password: 'test' },
  { label: 'Inventory manager', email: 'manager@local', password: 'test' },
];

const TEST_ACCOUNTS = [
  { label: 'Donor', email: 'donor@test.com', password: 'Test@1234' },
  { label: 'Volunteer', email: 'volunteer@test.com', password: 'Test@1234' },
  { label: 'Inventory manager', email: 'manager@test.com', password: 'Test@1234' },
];

/**
 * Props (connect to your existing auth):
 *   onLogin({ email, password })  async; throw an Error to show its message
 */
export default function LandingPage({ onLogin }) {
  const [form, setForm] = useState({ email: '', password: '' });
  const [show, setShow] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  const set = (k) => (e) => setForm((f) => ({ ...f, [k]: e.target.value }));
  const ready = form.email.trim() && form.password;
  const quickAccounts = localTestEnabled ? LOCAL_ACCOUNTS : TEST_ACCOUNTS;

  async function submit(e) {
    e.preventDefault();
    if (!ready || busy) return;
    setBusy(true);
    setError('');
    try {
      await onLogin?.({ email: form.email.trim(), password: form.password });
    } catch (err) {
      setError(err?.message || 'We could not sign you in. Check your details and try again.');
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="lp">
      <header className="lp-top">
        <div className="lp-brand">
          <BrandMark size={30} />
          <span className="lp-brand-name">Blanket Run<span>Winter relief logistics</span></span>
        </div>
        <span className="lp-season">Winter 2026&ndash;27</span>
      </header>

      <main className="lp-grid">
        <section className="lp-intro" aria-labelledby="lp-h">
          <h1 id="lp-h" className="lp-title">Warm clothes.<br />Short journeys.</h1>
          <p className="lp-lede">
            Donate a blanket or jacket at a hub near you. A volunteer carries it to a shelter that needs it, so warm
            clothing reaches people this winter instead of sitting in storage.
          </p>
        </section>

        <aside className="lp-panel" aria-label="Sign in">
          <h2 className="lp-panel-title">Sign in</h2>
          <form onSubmit={submit} className="form" noValidate>
            {error && <Banner kind="err" onClose={() => setError('')}>{error}</Banner>}
            <div className="field">
              <span className="label">Quick test autofill</span>
              <div className="lp-demo">
                {quickAccounts.map((account) => <button key={account.email} type="button" className="btn btn--sm lp-demo-btn"
                  disabled={busy} onClick={() => { setForm({ email: account.email, password: account.password }); setError(''); }}>
                  Fill {account.label}
                </button>)}
              </div>
            </div>
            <div className="field">
              <label className="label" htmlFor="lp-email">Email or username</label>
              <input id="lp-email" className="input" type="text" autoComplete="username" autoCapitalize="none" spellCheck={false}
                value={form.email} onChange={set('email')} />
            </div>
            <div className="field">
              <label className="label" htmlFor="lp-pw">
                Password
                <button type="button" className="lp-toggle" onClick={() => setShow((s) => !s)} aria-pressed={show}>{show ? 'Hide' : 'Show'}</button>
              </label>
              <input id="lp-pw" className="input" type={show ? 'text' : 'password'} autoComplete="current-password"
                value={form.password} onChange={set('password')} />
            </div>
            <button type="submit" className="btn btn--primary btn--block lp-submit" disabled={!ready || busy}>
              {busy ? 'Signing in\u2026' : 'Sign in'}
            </button>
          </form>

        </aside>

        <section className="lp-sample" aria-labelledby="lp-steps-h">
          <h2 id="lp-steps-h" className="lp-sec-title">What happens to a donation</h2>
          <ol className="lp-steps">
            <li><strong>You drop it off</strong><p>Bring a blanket or jacket to your nearest hub and log it in the app.</p></li>
            <li><strong>The hub confirms it</strong><p>The inventory manager checks it in and adds it to the hub&rsquo;s stock.</p></li>
            <li><strong>A volunteer collects it</strong><p>A volunteer nearby takes it to a shelter that needs it.</p></li>
            <li><strong>It reaches someone</strong><p>You can follow its status until it is delivered.</p></li>
          </ol>
        </section>

        <section className="lp-roles" aria-label="Who uses Blanket Run">
          <h2 className="lp-roles-title">Three ways to help</h2>
          <ul>
            {ROLE_INFO.map((r) => (
              <li key={r.value}>
                <span className="lp-role-icon"><Icon name={r.icon} size={18} /></span>
                <div><strong>{r.name}</strong><p>{r.text}</p></div>
              </li>
            ))}
          </ul>
        </section>
      </main>

      <footer className="lp-foot">Blanket Run &middot; Winter relief logistics</footer>
    </div>
  );
}

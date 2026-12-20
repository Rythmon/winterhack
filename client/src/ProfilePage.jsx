import { useEffect, useState } from 'react';
import { api, canonicalFlowEnabled } from './api.js';
import { Banner, PageHead, roleLabel } from './ui.jsx';

export default function ProfilePage({ user }) {
  const [volunteerRequest, setVolunteerRequest] = useState(null);
  const [volunteerRequests, setVolunteerRequests] = useState([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const userId = user?.id || user?.email || (user?.role === 'DONOR' ? 'demo-donor' : null);

  useEffect(() => {
    if (user?.role !== 'DONOR' || !userId) return;
    api.getVolunteerRoleRequest(userId).then(setVolunteerRequest);
  }, [user?.role, userId]);

  useEffect(() => {
    if (user?.role !== 'INVENTORY_MANAGER') return;
    api.getVolunteerRoleRequests().then(setVolunteerRequests);
  }, [user?.role]);

  async function decideVolunteerRoleRequest(id, decision) {
    setBusy(true);
    setError('');
    try {
      const updated = await api.decideVolunteerRoleRequest(id, decision);
      setVolunteerRequests((list) => list.map((r) => r.id === id ? updated : r));
    } catch (err) {
      setError(err?.message || 'Could not save your decision.');
    } finally {
      setBusy(false);
    }
  }

  async function requestVolunteerRole() {
    setBusy(true);
    setError('');
    try {
      setVolunteerRequest(await api.requestVolunteerRole({ userId, name: user.name, email: user.email }));
    } catch (err) {
      setError(err?.message || 'Could not save your request.');
    } finally {
      setBusy(false);
    }
  }

  return (
    <>
      <PageHead eyebrow="Profile" title={user?.name ?? 'Your profile'} lede="Your account in Blanket Run." />
      <section className="panel"><div className="panel-body">
        <dl className="dl">
          <dt>Name</dt><dd>{user?.name ?? '\u2013'}</dd>
          <dt>Role</dt><dd>{roleLabel(user?.role)}</dd>
          {user?.email && (<><dt>Email</dt><dd>{user.email}</dd></>)}
        </dl>
      </div></section>
      {user?.role === 'DONOR' && <section className="panel" style={{ marginTop: 20 }}>
        <div className="panel-body">
          <h2 className="panel-title">Become a volunteer</h2>
          <p>Help move donated clothes from donors and inventory hubs to places that need them.</p>
          {error && <Banner kind="err">{error}</Banner>}
          {volunteerRequest ? (
            <p className="muted">Request status: <strong>{volunteerRequest.status}</strong>. {canonicalFlowEnabled ? 'After approval, sign in again to use the volunteer role.' : 'Manager decisions are saved on this device.'}</p>
          ) : (
            <button type="button" className="btn btn--primary" disabled={busy} onClick={requestVolunteerRole}>
              {busy ? 'Saving request…' : 'Request to be a volunteer'}
            </button>
          )}
        </div>
      </section>}
      {user?.role === 'INVENTORY_MANAGER' && <section className="panel" style={{ marginTop: 20 }}>
        <div className="panel-body">
          <h2 className="panel-title">Volunteer role requests</h2>
          {error && <Banner kind="err">{error}</Banner>}
          {volunteerRequests.length === 0 ? <p className="muted">No volunteer requests yet.</p> : (
            <ul className="rows">
              {volunteerRequests.map((r) => <li key={r.id} className="row row--wrap">
                <div className="row-main"><strong>{r.name}</strong><div className="row-sub">{r.email || r.userId} · {r.status}</div></div>
                {r.status === 'PENDING' && <div className="row-end" style={{ display: 'flex', gap: 8 }}>
                  <button type="button" className="btn btn--sm" disabled={busy} onClick={() => decideVolunteerRoleRequest(r.id, 'DECLINED')}>Decline</button>
                  <button type="button" className="btn btn--sm btn--primary" disabled={busy} onClick={() => decideVolunteerRoleRequest(r.id, 'APPROVED')}>Approve</button>
                </div>}
              </li>)}
            </ul>
          )}
        </div>
      </section>}
    </>
  );
}

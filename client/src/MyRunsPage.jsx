import { useState } from 'react';
import { Link } from 'react-router-dom';
import { api } from './api';
import { Banner, Empty, PageHead, RouteStops, SkeletonRows, StatusPill, fmt, itemLabel, useLoad } from './ui.jsx';

const NEXT = {
  APPROVED: { to: 'IN_TRANSIT', label: 'Mark picked up' },
  IN_TRANSIT: { to: 'DELIVERED', label: 'Mark delivered' },
};
const DONE = ['DELIVERED', 'DECLINED'];
const stat = (r) => String(r.status).toUpperCase();

export default function MyRunsPage() {
  const { data: runs, error, setData } = useLoad(() => api.getMyRuns(), []);
  const [tab, setTab] = useState('active');
  const [busy, setBusy] = useState(null);
  const [notice, setNotice] = useState(null);

  const shown = (runs ?? []).filter((r) => (tab === 'done' ? DONE.includes(stat(r)) : !DONE.includes(stat(r))));

  async function advance(r) {
    const step = NEXT[stat(r)];
    if (!step) return;
    setBusy(r.id);
    setNotice(null);
    try {
      await api.updateRun(r.id, step.to);
      setData((list) => list.map((x) => (x.id === r.id ? { ...x, status: step.to } : x)));
    } catch (e) {
      setNotice({ kind: 'err', text: e?.message || 'Could not update this run.' });
    } finally {
      setBusy(null);
    }
  }

  return (
    <>
      <PageHead eyebrow="My runs" title="Your deliveries" lede="Runs you requested. Once approved, pick up at the hub and mark each step as you go.">
        <Link to="/runs" className="btn">Find runs</Link>
      </PageHead>
      {(error || notice) && <div style={{ marginBottom: 20 }}><Banner kind={notice?.kind ?? 'err'} onClose={notice ? () => setNotice(null) : undefined}>{notice?.text ?? error}</Banner></div>}

      <div className="toolbar">
        <div className="seg" role="group" aria-label="Filter runs">
          <button type="button" aria-pressed={tab === 'active'} onClick={() => setTab('active')}>Active</button>
          <button type="button" aria-pressed={tab === 'done'} onClick={() => setTab('done')}>Finished</button>
        </div>
        <span className="panel-meta num">{runs ? `${shown.length} run${shown.length === 1 ? '' : 's'}` : ''}</span>
      </div>

      {!runs ? <div className="panel"><SkeletonRows count={3} /></div> : shown.length === 0 ? (
        <div className="panel"><Empty title={tab === 'done' ? 'No finished runs' : 'No active runs'}>{tab === 'done' ? 'Delivered runs will be listed here.' : 'Request a run from Nearby runs and it will appear here.'}</Empty></div>
      ) : (
        <ul className="cards">
          {shown.map((r) => {
            const step = NEXT[stat(r)];
            return (
              <li key={r.id} className="card">
                <div className="match-top">
                  <span className="match-item"><span className="num">{fmt(r.quantity)}</span> &times; {itemLabel(r.itemType)}</span>
                  <StatusPill status={r.status} />
                </div>
                <RouteStops from={r.collectionPoint} to={r.shelter} />
                <div className="match-actions">
                  <span className="muted num">{r.distanceKm != null ? `${Number(r.distanceKm).toFixed(1)} km run` : ''}</span>
                  {step ? (
                    <button type="button" className="btn btn--sm btn--primary" disabled={busy === r.id} onClick={() => advance(r)}>{busy === r.id ? 'Saving\u2026' : step.label}</button>
                  ) : stat(r) === 'PENDING' || stat(r) === 'REQUESTED' ? <span className="muted">Waiting for the inventory manager</span> : null}
                </div>
              </li>
            );
          })}
        </ul>
      )}
    </>
  );
}

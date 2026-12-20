import { useState } from 'react';
import { Link } from 'react-router-dom';
import { api, canonicalFlowEnabled } from './api';
import { Banner, Empty, PageHead, RouteStops, SkeletonRows, StatusPill, fmt, itemLabel, useLoad } from './ui.jsx';

const NEXT = {
  APPROVED: { to: 'IN_TRANSIT', label: 'Mark picked up' },
  TAKEN: { to: 'IN_TRANSIT', label: 'Mark picked up' },
  IN_TRANSIT: { to: 'DELIVERED', label: 'Mark delivered' },
};
const DONE = ['DELIVERED', 'DECLINED'];
const stat = (r) => String(r.status).toUpperCase();

export default function MyRunsPage() {
  const { data: runs, error, setData } = useLoad(() => api.getMyRuns(), []);
  const [tab, setTab] = useState('active');
  const [busy, setBusy] = useState(null);
  const [notice, setNotice] = useState(null);
  const [deliveryDetails, setDeliveryDetails] = useState({});

  const shown = (runs ?? []).filter((r) => (tab === 'done' ? DONE.includes(stat(r)) : !DONE.includes(stat(r))));

  async function advance(r) {
    const step = stat(r) === 'IN_TRANSIT' && canonicalFlowEnabled
      ? { to: 'DELIVERY_REPORTED', label: 'Report delivery' }
      : NEXT[stat(r)];
    if (!step) return;
    setBusy(r.id);
    setNotice(null);
    try {
      await api.updateRun(r.id, step.to, step.to === 'DELIVERY_REPORTED' ? {
        deliveredQty: Number(r.quantity),
        receivedBy: deliveryDetails[r.id]?.receivedBy?.trim() || null,
        note: deliveryDetails[r.id]?.note?.trim() || '',
      } : {});
      setData((list) => list.map((x) => (x.id === r.id ? { ...x, status: step.to } : x)));
    } catch (e) {
      setNotice({ kind: 'err', text: e?.message || 'Could not update this run.' });
    } finally {
      setBusy(null);
    }
  }

  async function backOff(r) {
    setBusy(r.id);
    setNotice(null);
    try {
      await api.backOffRun(r.id);
      setData((list) => list.map((x) => x.id === r.id ? { ...x, status: 'DECLINED' } : x));
      setNotice({ kind: 'ok', text: 'You backed off this run.' });
    } catch (e) {
      setNotice({ kind: 'err', text: e?.message || 'Could not back off this run.' });
    } finally {
      setBusy(null);
    }
  }

  return (
    <>
      <PageHead eyebrow="My runs" title="Your deliveries" lede="Requested runs appear here. After manager approval, collect from the donor or hub and mark each step as you go.">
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
            const step = stat(r) === 'IN_TRANSIT' && canonicalFlowEnabled
              ? { to: 'DELIVERY_REPORTED', label: 'Report delivery' }
              : NEXT[stat(r)];
            return (
              <li key={r.id} className="card">
                <div className="match-top">
                  <span className="match-item"><span className="num">{fmt(r.quantity)}</span> &times; {itemLabel(r.itemType)}</span>
                  {stat(r) === 'APPROVED' ? <span className="tag">Taken</span> : <StatusPill status={r.status} />}
                </div>
                <RouteStops from={r.collectionPoint} to={r.shelter} />
                {canonicalFlowEnabled && stat(r) === 'IN_TRANSIT' && <div className="form-row" style={{ marginTop: 12 }}>
                  <div className="field"><label className="label" htmlFor={`received-${r.id}`}>Received by (if known)</label><input id={`received-${r.id}`} className="input" value={deliveryDetails[r.id]?.receivedBy ?? ''} onChange={(event) => setDeliveryDetails((current) => ({ ...current, [r.id]: { ...current[r.id], receivedBy: event.target.value } }))} placeholder={r.kind === 'DONOR_PICKUP' ? 'Hub manager' : 'Shelter contact'} /></div>
                  <div className="field"><label className="label" htmlFor={`delivery-note-${r.id}`}>Delivery note</label><input id={`delivery-note-${r.id}`} className="input" value={deliveryDetails[r.id]?.note ?? ''} onChange={(event) => setDeliveryDetails((current) => ({ ...current, [r.id]: { ...current[r.id], note: event.target.value } }))} placeholder="Where the items were handed over" /></div>
                </div>}
                <div className="match-actions">
                  <span className="muted num">{r.distanceKm != null ? `${Number(r.distanceKm).toFixed(1)} km run` : ''}</span>
                  {step ? (
                    <button type="button" className="btn btn--sm btn--primary" disabled={busy === r.id} onClick={() => advance(r)}>{busy === r.id ? 'Saving\u2026' : step.label}</button>
                  ) : stat(r) === 'PENDING' || stat(r) === 'REQUESTED' ? <span className="muted">Waiting for the inventory manager</span> : stat(r) === 'DELIVERY_REPORTED' ? <span className="muted">Waiting for delivery verification</span> : null}
                  {!DONE.includes(stat(r)) && (!canonicalFlowEnabled || !['IN_TRANSIT', 'DELIVERY_REPORTED'].includes(stat(r))) && <button type="button" className="btn btn--sm" disabled={busy === r.id} onClick={() => backOff(r)}>Back off</button>}
                </div>
              </li>
            );
          })}
        </ul>
      )}
    </>
  );
}

import { useState } from 'react';
import { api } from './api';
import { Banner, Empty, PageHead, RouteStops, SkeletonRows, Urgency, fmt, itemLabel, timeAgo, useLoad } from './ui.jsx';

export default function VolunteerRequestsPage() {
  const { data, error, setData, reload } = useLoad(async () => {
    const [pending, approved] = await Promise.all([
      api.getRunRequests('PENDING'), api.getRunRequests('APPROVED'),
    ]);
    return { pending, approved };
  }, [], { pending: [], approved: [] });
  const reqs = data?.pending;
  const approved = data?.approved ?? [];
  const [busy, setBusy] = useState(null);
  const [notice, setNotice] = useState(null);

  async function decide(r, decision) {
    setBusy(`${r.id}:${decision}`);
    setNotice(null);
    try {
      const result = await api.decideRunRequest(r.id, decision);
      setData((current) => ({
        ...current,
        pending: current.pending.filter((x) => x.id !== r.id),
        approved: decision === 'APPROVE'
          ? [...current.approved, { ...r, ...result, id: r.id, status: 'APPROVED' }]
          : current.approved,
      }));
      setNotice({
        kind: 'ok',
        text: decision === 'APPROVE'
          ? r.kind === 'DONOR_PICKUP'
            ? 'Approved. The volunteer can now collect the donor listing and deliver it to the collection hub.'
            : `Approved. ${fmt(r.quantity)} \u00d7 ${itemLabel(r.itemType)} is now reserved at ${r.collectionPoint?.name}.`
          : 'Request declined.',
      });
    } catch (e) {
      setNotice({ kind: 'err', text: e?.message || 'Could not save your decision.' });
    } finally {
      setBusy(null);
    }
  }

  return (
    <>
      <PageHead eyebrow="Volunteer requests" title="Run approvals" lede="Oldest requests appear first. Approve donor pickups and hub deliveries in first come, first served order.">
        <button type="button" className="btn" onClick={reload}>Refresh</button>
      </PageHead>
      {(error || notice) && <div style={{ marginBottom: 20 }}><Banner kind={notice?.kind ?? 'err'} onClose={notice ? () => setNotice(null) : undefined}>{notice?.text ?? error}</Banner></div>}

      <section className="summary-strip" aria-label="Run approval totals">
        <div><div className="stat-big num">{reqs ? fmt(reqs.length) : '\u2013'}</div><div className="stat-cap">Awaiting approval</div></div>
        <div><div className="stat-big num" style={{ color: 'var(--ok)' }}>{data ? fmt(approved.length) : '\u2013'}</div><div className="stat-cap">Approved requests</div></div>
      </section>

      {!reqs ? <div className="panel"><SkeletonRows count={3} /></div> : reqs.length === 0 ? (
        <div className="panel"><Empty title="No requests waiting">Volunteer requests will appear here.</Empty></div>
      ) : (
        <ul className="cards">
          {reqs.map((r) => (
            <li key={r.id} className="card">
              <div className="match-top">
                <span className="match-item"><span className="num">{fmt(r.quantity)}</span> &times; {itemLabel(r.itemType)}</span>
                <Urgency level={r.urgency} />
              </div>
              <div className="row-sub">{r.volunteer?.name ?? 'Volunteer'}{r.createdAt ? ` \u00b7 requested ${timeAgo(r.createdAt)}` : ''}</div>
              <RouteStops from={r.collectionPoint} to={r.shelter} />
              <div className="match-actions">
                <button type="button" className="btn btn--sm" disabled={!!busy} onClick={() => decide(r, 'DECLINE')}>{busy === `${r.id}:DECLINE` ? 'Declining\u2026' : 'Decline'}</button>
                <button type="button" className="btn btn--sm btn--primary" disabled={!!busy} onClick={() => decide(r, 'APPROVE')}>{busy === `${r.id}:APPROVE` ? 'Approving\u2026' : 'Approve run'}</button>
              </div>
            </li>
          ))}
        </ul>
      )}
      {data && approved.length > 0 && <section className="panel" style={{ marginTop: 20 }} aria-label="Approved volunteer requests">
        <div className="panel-head"><h2 className="panel-title">Approved volunteer requests</h2><span className="panel-meta num">{fmt(approved.length)}</span></div>
        <ul className="rows rows--stack">{approved.map((r) => <li key={r.id} className="row row--wrap">
          <div className="row-main">
            <div className="row-title">{fmt(r.quantity)} &times; {itemLabel(r.itemType)}</div>
            <div className="row-sub">{r.volunteer?.name ?? r.volunteerId ?? 'Volunteer'}{r.decidedAt ? ` · approved ${timeAgo(r.decidedAt)}` : ''}</div>
            <RouteStops from={r.collectionPoint} to={r.shelter} />
          </div>
          <span className="tag">Approved</span>
        </li>)}</ul>
      </section>}
    </>
  );
}

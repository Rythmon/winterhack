import { useState } from 'react';
import { api } from './api';
import { Banner, Empty, PageHead, RouteStops, SkeletonRows, Urgency, fmt, itemLabel, timeAgo, useLoad } from './ui.jsx';

export default function VolunteerRequestsPage() {
  const { data: reqs, error, setData } = useLoad(() => api.getRunRequests(), []);
  const [busy, setBusy] = useState(null);
  const [notice, setNotice] = useState(null);

  async function decide(r, decision) {
    setBusy(`${r.id}:${decision}`);
    setNotice(null);
    try {
      await api.decideRunRequest(r.id, decision);
      setData((list) => list.filter((x) => x.id !== r.id));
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
      <PageHead eyebrow="Volunteer requests" title="Runs waiting for approval" lede="Oldest requests appear first. Approve donor pickups and hub deliveries in first come, first served order." />
      {(error || notice) && <div style={{ marginBottom: 20 }}><Banner kind={notice?.kind ?? 'err'} onClose={notice ? () => setNotice(null) : undefined}>{notice?.text ?? error}</Banner></div>}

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
    </>
  );
}

import { useState } from 'react';
import { api } from './api';
import { Banner, Empty, PageHead, SkeletonRows, fmt, itemLabel, timeAgo, useLoad } from './ui.jsx';

export default function DonationRequestsPage() {
  const { data: reqs, error, setData } = useLoad(() => api.getDonationRequestsInbox(), []);
  const [busy, setBusy] = useState(null);
  const [notice, setNotice] = useState(null);

  async function decide(r, decision) {
    setBusy(`${r.id}:${decision}`);
    setNotice(null);
    try {
      await api.decideDonationRequest(r.id, decision);
      setData((list) => list.filter((x) => x.id !== r.id));
      setNotice({
        kind: 'ok',
        text:
          decision === 'APPROVE'
            ? `Approved ${fmt(r.quantity)} \u00d7 ${itemLabel(r.itemType)} for ${r.locality}. Donors nearby can now see this request.`
            : `Declined request for ${r.locality}.`,
      });
    } catch (e) {
      setNotice({ kind: 'err', text: e?.message || 'Could not save your decision.' });
    } finally {
      setBusy(null);
    }
  }

  return (
    <>
      <PageHead
        eyebrow="Donation requests"
        title="Volunteer-raised requests"
        lede="Approve requests from volunteers so donors nearby can contribute directly. Declined requests stay hidden from donors."
      />

      {(error || notice) && (
        <div style={{ marginBottom: 20 }}>
          <Banner kind={notice?.kind ?? 'err'} onClose={notice ? () => setNotice(null) : undefined}>
            {notice?.text ?? error}
          </Banner>
        </div>
      )}

      <section className="panel" aria-label="Pending volunteer donation requests">
        {!reqs ? (
          <SkeletonRows count={3} />
        ) : reqs.length === 0 ? (
          <Empty title="No requests waiting">Volunteer-raised donation requests will appear here for review.</Empty>
        ) : (
          <ul className="rows rows--stack">
            {reqs.map((r) => (
              <li key={r.id} className="row row--wrap">
                <div className="row-main">
                  <div className="row-title">
                    <span className="num">{fmt(r.quantity)}</span> &times; {itemLabel(r.itemType)}
                  </div>
                  <div className="row-sub">
                    {r.locality} &middot; {r.volunteer?.name ?? 'Volunteer'}
                    {r.createdAt ? ` \u00b7 ${timeAgo(r.createdAt)}` : ''}
                  </div>
                  {r.note && <div className="note">{r.note}</div>}
                </div>
                <div className="row-end" style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
                  <button
                    type="button"
                    className="btn btn--sm"
                    disabled={!!busy}
                    onClick={() => decide(r, 'DECLINE')}
                  >
                    {busy === `${r.id}:DECLINE` ? 'Declining\u2026' : 'Decline'}
                  </button>
                  <button
                    type="button"
                    className="btn btn--sm btn--primary"
                    disabled={!!busy}
                    onClick={() => decide(r, 'APPROVE')}
                  >
                    {busy === `${r.id}:APPROVE` ? 'Approving\u2026' : 'Approve'}
                  </button>
                </div>
              </li>
            ))}
          </ul>
        )}
      </section>
    </>
  );
}

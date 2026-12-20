import { useState } from 'react';
import { api } from './api';
import { Banner, Empty, PageHead, SkeletonRows, fmt, itemLabel, timeAgo, useLoad } from './ui.jsx';

export default function DonationsInboxPage() {
  const { data, error, setData, reload } = useLoad(async () => {
    const [pending, approved] = await Promise.all([
      api.getDonationsInbox(),
      api.getReceivedDonations(),
    ]);
    return { pending, approved };
  }, [], { pending: [], approved: [] });
  const items = data?.pending;
  const approved = data?.approved ?? [];
  const [busy, setBusy] = useState(null);
  const [notice, setNotice] = useState(null);

  async function confirm(d) {
    setBusy(d.id);
    setNotice(null);
    try {
      await api.confirmDonation(d.id);
      setData((current) => ({
        ...current,
        pending: current.pending.filter((x) => x.id !== d.id),
        approved: [...current.approved, { ...d, status: 'RECEIVED' }],
      }));
      setNotice({ kind: 'ok', text: `${fmt(d.quantity)} \u00d7 ${itemLabel(d.itemType)} added to ${d.collectionPoint?.name ?? 'hub'} stock.` });
    } catch (e) {
      setNotice({ kind: 'err', text: e?.message || 'Could not confirm this donation.' });
    } finally {
      setBusy(null);
    }
  }

  return (
    <>
      <PageHead eyebrow="Donations inbox" title="Donations to confirm" lede="Confirm receipt after the volunteer reports the full drop-off at the collection hub.">
        <button type="button" className="btn" onClick={reload}>Refresh</button>
      </PageHead>
      {(error || notice) && <div style={{ marginBottom: 20 }}><Banner kind={notice?.kind ?? 'err'} onClose={notice ? () => setNotice(null) : undefined}>{notice?.text ?? error}</Banner></div>}

      <section className="summary-strip" aria-label="Donation approval totals">
        <div><div className="stat-big num">{items ? fmt(items.length) : '\u2013'}</div><div className="stat-cap">Awaiting confirmation</div></div>
        <div><div className="stat-big num" style={{ color: 'var(--ok)' }}>{data ? fmt(approved.length) : '\u2013'}</div><div className="stat-cap">Approved donations</div></div>
      </section>

      <section className="panel" aria-label="Incoming donations">
        {!items ? <SkeletonRows /> : items.length === 0 ? <Empty title="Inbox is clear">New donor entries will arrive here.</Empty> : (
          <ul className="rows rows--stack">
            {items.map((d) => (
              <li key={d.id} className="row row--wrap">
                <div className="row-main">
                  <div className="row-title"><span className="num">{fmt(d.quantity)}</span> &times; {itemLabel(d.itemType)}</div>
                  <div className="row-sub">{d.donor?.name ?? 'Donor'} to {d.collectionPoint?.name}{d.createdAt ? ` \u00b7 ${timeAgo(d.createdAt)}` : ''}</div>
                  {d.pickupNote && <div className="note">{d.pickupNote}</div>}
                </div>
                <div className="row-end">
                  {d.pickupStatus === 'DELIVERY_REPORTED'
                    ? <button type="button" className="btn btn--sm btn--primary" disabled={busy === d.id} onClick={() => confirm(d)}>{busy === d.id ? 'Confirming\u2026' : 'Confirm received'}</button>
                    : <span className="muted">{d.pickupStatus === 'NEEDS_REVIEW' ? 'Drop-off under review' : 'Waiting for volunteer drop-off'}</span>}
                </div>
              </li>
            ))}
          </ul>
        )}
      </section>
      {data && approved.length > 0 && <section className="panel" style={{ marginTop: 20 }} aria-label="Approved donations">
        <div className="panel-head"><h2 className="panel-title">Approved donations</h2><span className="panel-meta num">{fmt(approved.length)}</span></div>
        <ul className="rows rows--stack">{approved.map((d) => <li key={d.id} className="row row--wrap">
          <div className="row-main">
            <div className="row-title"><span className="num">{fmt(d.quantity)}</span> &times; {itemLabel(d.itemType)}</div>
            <div className="row-sub">{d.donor?.name ?? 'Donor'} to {d.collectionPoint?.name}{d.createdAt ? ` \u00b7 ${timeAgo(d.createdAt)}` : ''}</div>
          </div>
          <span className="tag">Approved</span>
        </li>)}</ul>
      </section>}
    </>
  );
}

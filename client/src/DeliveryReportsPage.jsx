import { useState } from 'react';
import { api } from './api.js';
import { Banner, Empty, PageHead, RouteStops, SkeletonRows, fmt, itemLabel, useLoad } from './ui.jsx';

export default function DeliveryReportsPage() {
  const { data: reports, error, setData } = useLoad(() => api.getDeliveryReports(), []);
  const [busy, setBusy] = useState(null);
  const [notice, setNotice] = useState(null);

  async function decide(report, decision) {
    setBusy(report.reportId);
    setNotice(null);
    try {
      await api.decideDeliveryReport(report.reportId, decision);
      setData((current) => current.filter((item) => item.reportId !== report.reportId));
      setNotice({ kind: 'ok', text: decision === 'VERIFY' ? 'Delivery verified.' : 'Delivery marked for reconciliation.' });
    } catch (cause) {
      setNotice({ kind: 'err', text: cause?.message || 'Could not save the decision.' });
    } finally {
      setBusy(null);
    }
  }

  return <>
    <PageHead eyebrow="Delivery reports" title="Verify deliveries" lede="Check volunteer deliveries to collection hubs and destinations." />
    {(error || notice) && <div style={{ marginBottom: 20 }}><Banner kind={notice?.kind ?? 'err'} onClose={notice ? () => setNotice(null) : undefined}>{notice?.text ?? error}</Banner></div>}
    {!reports ? <div className="panel"><SkeletonRows count={3} /></div> : reports.length === 0 ? (
      <div className="panel"><Empty title="No reports waiting">Reported deliveries will appear here.</Empty></div>
    ) : <ul className="cards">{reports.map((report) => <li key={report.reportId} className="card">
      <div className="match-top"><span className="match-item">{fmt(report.deliveredQty)} × {itemLabel(report.itemType)}</span><span className="tag">{report.kind === 'DONOR_PICKUP' ? 'Donor → hub' : 'Reported'}</span></div>
      <RouteStops from={report.collectionPoint ?? report.hub} to={report.shelter ?? report.destination} />
      <div className="row-sub">Volunteer: {report.volunteerName ?? report.volunteerId ?? 'Volunteer'}{report.receivedBy ? ` · Received by ${report.receivedBy}` : ''}</div>
      {report.note && <div className="note">{report.note}</div>}
      <div className="match-actions">
        <button type="button" className="btn btn--sm" disabled={busy === report.reportId} onClick={() => decide(report, 'DISPUTE')}>Dispute</button>
        <button type="button" className="btn btn--sm btn--primary" disabled={busy === report.reportId} onClick={() => decide(report, 'VERIFY')}>Verify delivery</button>
      </div>
    </li>)}</ul>}
  </>;
}

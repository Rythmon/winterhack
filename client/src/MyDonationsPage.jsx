import { Link } from 'react-router-dom';
import { api } from './api';
import { Banner, Empty, PageHead, SkeletonRows, StatusPill, fmt, itemLabel, timeAgo, useLoad } from './ui.jsx';

export default function MyDonationsPage() {
  const { data: items, error } = useLoad(() => api.getMyDonations(), []);
  const sum = (pred) => (items ?? []).filter(pred).reduce((a, d) => a + Number(d.quantity || 0), 0);
  const is = (s) => (d) => String(d.status).toUpperCase() === s;

  return (
    <>
      <PageHead eyebrow="My donations" title="What you have given" lede="Every donation you log, and where it is on the way to a shelter.">
        <Link to="/donate" className="btn btn--primary">New donation</Link>
      </PageHead>
      {error && <div style={{ marginBottom: 20 }}><Banner kind="err">{error}</Banner></div>}

      <section className="summary-strip" aria-label="Totals">
        <div><div className="stat-big num">{fmt(sum(() => true))}</div><div className="stat-cap">Items given</div></div>
        <div><div className="stat-big num">{fmt(sum(is('SUBMITTED')))}</div><div className="stat-cap">Awaiting confirmation</div></div>
        <div><div className="stat-big num" style={{ color: 'var(--ok)' }}>{fmt(sum(is('DELIVERED')))}</div><div className="stat-cap">Delivered to shelters</div></div>
      </section>

      <section className="panel" aria-label="Donation history">
        {!items ? <SkeletonRows /> : items.length === 0 ? <Empty title="No donations yet">Log your first one and it will show up here.</Empty> : (
          <ul className="rows">
            {items.map((d) => (
              <li key={d.id} className="row">
                <div className="row-main">
                  <div className="row-title"><span className="num">{fmt(d.quantity)}</span> &times; {itemLabel(d.itemType)}</div>
                  {d.photo && <img className="donation-list-photo" src={d.photo} alt={`${d.itemType} donation`} />}
                  <div className="row-sub">{d.collectionPoint?.name}{d.createdAt ? ` · ${timeAgo(d.createdAt)}` : ''}</div>
                  {(d.latitude != null || d.longitude != null) && <div className="row-sub">Donor location: {d.latitude}, {d.longitude}</div>}
                </div>
                <div className="row-end"><StatusPill status={d.status} /></div>
              </li>
            ))}
          </ul>
        )}
      </section>
    </>
  );
}

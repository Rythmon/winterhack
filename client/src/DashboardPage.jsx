import { useState } from 'react';
import { Link } from 'react-router-dom';
import { api, canonicalFlowEnabled } from './api';
import { Banner, Empty, Icon, PageHead, SkeletonRows, StatusPill, Urgency, fmt, itemLabel, useLoad } from './ui.jsx';

const settle = (p, fb) => p.then((v) => v).catch(() => fb);
const stockBreakdown = (summary = {}) => Object.entries(summary)
  .filter(([, quantity]) => Number(quantity) > 0)
  .map(([type, quantity]) => `${itemLabel(type)}: ${fmt(quantity)}`)
  .join(' · ');

// Inventory manager overview.
export default function DashboardPage() {
  const { data } = useLoad(async () => {
    const [summary, needs, points, health, inbox, requests, donationRequests] = await Promise.all([
      settle(api.getSummary(), null),
      settle(api.getOpenNeeds(), []),
      settle(api.getCollectionPoints(), []),
      settle(api.getHealth(), null),
      settle(api.getDonationsInbox(), []),
      settle(api.getRunRequests(), []),
      settle(api.getDonationRequestsInbox(), []),
    ]);
    return { summary, needs, points, health, inbox, requests, donationRequests };
  }, [], { summary: null, needs: [], points: [], health: null, inbox: [], requests: [], donationRequests: [] });

  const s = data?.summary;
  const total = Number(s?.totalDonated) || 0;
  const share = (v) => (total ? `${Math.max(0, (Number(v) / total) * 100)}%` : '0%');
  const toConfirm = (data?.inbox ?? []).length;
  const toApprove = (data?.requests ?? []).filter((r) => !r.status || ['PENDING', 'REQUESTED'].includes(String(r.status).toUpperCase())).length;
  const toReviewRequests = (data?.donationRequests ?? []).length;

  const [optPlan, setOptPlan] = useState(null);
  const [optBusy, setOptBusy] = useState(false);
  const [optError, setOptError] = useState('');

  async function runOptimizer() {
    setOptBusy(true);
    setOptError('');
    try {
      const result = await api.getOptimizerPlan({});
      setOptPlan(result);
    } catch (err) {
      setOptError(err?.message || 'Could not generate distribution plan.');
    } finally {
      setOptBusy(false);
    }
  }

  const kpis = [
    ['Donated', s?.totalDonated],
    ['Available', s?.totalAvailable],
    ['In transit', s?.totalInTransit],
    ['Delivered', s?.totalDelivered],
    ['Open needs', s?.openNeeds],
  ];

  return (
    <>
      <PageHead eyebrow="Overview" title="Winter relief, at a glance" lede="Stock across your hubs, what shelters still need, and what is waiting on you." />

      <section className="attn" aria-label="Needs your attention">
        <Link to="/inbox" className="attn-item">
          <span className="attn-num num">{data ? fmt(toConfirm) : '\u2013'}</span>
          <span className="attn-text"><strong>Donations to confirm</strong>Items donors say they dropped off</span>
          <Icon name="arrow" size={16} />
        </Link>
        <Link to="/requests" className="attn-item">
          <span className="attn-num num">{data ? fmt(toApprove) : '\u2013'}</span>
          <span className="attn-text"><strong>Volunteer requests to approve</strong>Runs waiting for a decision</span>
          <Icon name="arrow" size={16} />
        </Link>
        {!canonicalFlowEnabled && <Link to="/donation-requests" className="attn-item">
          <span className="attn-num num">{data ? fmt(toReviewRequests) : '\u2013'}</span>
          <span className="attn-text"><strong>Donation requests to review</strong>Volunteer-raised requests waiting on you</span>
          <Icon name="arrow" size={16} />
        </Link>}
      </section>

      <section className="kpi-strip" aria-label="Key figures">
        {kpis.map(([label, v]) => (
          <div key={label} className="kpi">
            <div className="stat-big num">{s ? fmt(v) : '\u2013'}</div>
            <div className="stat-cap">{label}</div>
          </div>
        ))}
      </section>

      <section className="panel pipeline" aria-label="Stock pipeline">
        <div className="panel-head"><h2 className="panel-title">Stock pipeline</h2><span className="panel-meta num">{fmt(total)} items donated</span></div>
        <div className="panel-body">
          <div className="pipe-bar" role="img" aria-label="Share of donated items by stage">
            <i className="pipe pipe--delivered" style={{ width: share(s?.totalDelivered) }} />
            <i className="pipe pipe--transit" style={{ width: share(s?.totalInTransit) }} />
            <i className="pipe pipe--available" style={{ width: share(s?.totalAvailable) }} />
          </div>
          <div className="pipe-key">
            <span><i className="pipe pipe--delivered" /> Delivered</span>
            <span><i className="pipe pipe--transit" /> In transit</span>
            <span><i className="pipe pipe--available" /> Available at hubs</span>
          </div>
        </div>
      </section>

      <div className="grid-2">
        <section className="panel" aria-label="Shelter needs">
          <div className="panel-head"><h2 className="panel-title">Shelter needs</h2><Link to="/shelters" className="link">All shelters</Link></div>
          {!data ? <SkeletonRows /> : data.needs.length === 0 ? <Empty title="No open needs">Shelters with open requests will show here.</Empty> : (
            <ul className="rows">
              {data.needs.map((n) => (
                <li key={n.id ?? n.name} className="row">
                  <div className="row-main"><div className="row-title">{n.name}</div><div className="row-sub">{n.address}</div></div>
                  <div className="row-end"><Urgency level={n.urgency} /></div>
                </li>
              ))}
            </ul>
          )}
        </section>

        <section className="panel" aria-label="Collection points">
          <div className="panel-head"><h2 className="panel-title">Collection points</h2><Link to="/hubs" className="link">All hubs</Link></div>
          {!data ? <SkeletonRows /> : data.points.length === 0 ? <Empty title="No hubs yet" /> : (
            <ul className="rows">
              {data.points.map((p) => (
                <li key={p.id ?? p.name} className="row">
                  <div className="row-main"><div className="row-title">{p.name}</div><div className="row-sub">{p.address}</div><div className="row-sub">{stockBreakdown(p.stockSummary) || 'No confirmed stock'}</div></div>
                  <div className="row-end"><span className="num strong">{fmt(p.totalStock)}</span><span className="row-unit">in stock</span></div>
                </li>
              ))}
            </ul>
          )}
        </section>
      </div>

      {!canonicalFlowEnabled && <section className="panel" aria-label="Distribution optimizer" style={{ marginBottom: 20 }}>
        <div className="panel-head">
          <div>
            <h2 className="panel-title">Distribution optimizer</h2>
            <div className="row-sub">Recommended advisory plan from OptimizerLambda. Does not mutate stock or create claims.</div>
          </div>
          <button type="button" className="btn btn--primary btn--sm" onClick={runOptimizer} disabled={optBusy}>
            {optBusy ? 'Planning\u2026' : 'Generate distribution plan'}
          </button>
        </div>
        <div className="panel-body">
          {optError && <div style={{ marginBottom: 12 }}><Banner kind="err" onClose={() => setOptError('')}>{optError}</Banner></div>}
          {!optPlan ? (
            <Empty title="No plan generated yet">Run the optimizer to compute recommended batches, vehicle types, and unmet shelter demand.</Empty>
          ) : (
            <>
              <div className="kpi-strip" style={{ marginBottom: 16 }}>
                <div className="kpi"><div className="stat-big num">{fmt(optPlan.summary?.totalBatches ?? optPlan.proposedBatches?.length ?? 0)}</div><div className="stat-cap">Batches</div></div>
                <div className="kpi"><div className="stat-big num">{fmt(optPlan.summary?.totalUnitsPlanned ?? 0)}</div><div className="stat-cap">Units planned</div></div>
                <div className="kpi"><div className="stat-big num">{fmt(optPlan.summary?.unmetUnits ?? 0)}</div><div className="stat-cap">Unmet units</div></div>
                <div className="kpi"><div className="stat-big num">{fmt(Math.round(optPlan.summary?.totalEstimatedCost ?? 0))}</div><div className="stat-cap">Est. cost (INR)</div></div>
              </div>
              {optPlan.proposedBatches?.length > 0 ? (
                <ul className="rows">
                  {optPlan.proposedBatches.map((b, idx) => (
                    <li key={b.batchId || idx} className="row">
                      <div className="row-main">
                        <div className="row-title">
                          {b.cpName || b.cpId} &rarr; {(b.stops || []).map((st) => st.shelterName || st.shelterId).join(', ') || b.clusterId}
                        </div>
                        <div className="row-sub">
                          {b.truckType || 'TRUCK'} &middot; {fmt(b.totalUnits ?? 0)} units &middot; {Number(b.estimatedDistanceKm ?? 0).toFixed(1)} km &middot; {Object.entries(b.items || {}).map(([k, v]) => `${fmt(v)} ${itemLabel(k)}`).join(', ')}
                        </div>
                      </div>
                      <div className="row-end">
                        <span className="num strong">{fmt(Math.round(b.estimatedCost ?? 0))}</span>
                        <span className="row-unit">INR</span>
                      </div>
                    </li>
                  ))}
                </ul>
              ) : (
                <Empty title="No dispatchable batches">Either hub stock is insufficient or no open shelter needs match current rules.</Empty>
              )}
              {optPlan.unmetShelters?.length > 0 && (
                <div style={{ marginTop: 16 }}>
                  <div className="row-sub" style={{ marginBottom: 8 }}><strong>Unmet shelter demand ({optPlan.unmetShelters.length})</strong></div>
                  <ul className="rows">
                    {optPlan.unmetShelters.map((u, idx) => (
                      <li key={`${u.shelterId}-${u.itemType}-${idx}`} className="row">
                        <div className="row-main">
                          <div className="row-title">{u.shelterName || u.shelterId}</div>
                          <div className="row-sub">{fmt(u.remainingDemand)} &times; {itemLabel(u.itemType)} &middot; {u.clusterId || 'Unclustered'} &middot; {u.reason}</div>
                        </div>
                        <div className="row-end"><Urgency level={u.urgency} /></div>
                      </li>
                    ))}
                  </ul>
                </div>
              )}
            </>
          )}
        </div>
      </section>}

      <section className="health" aria-label="System health">
        <StatusPill status={data?.health?.status ?? 'UNKNOWN'} />
        <span>Service <strong>{data?.health?.service ?? '\u2013'}</strong></span>
        <span>Region <strong>{data?.health?.region ?? '\u2013'}</strong></span>
      </section>
    </>
  );
}

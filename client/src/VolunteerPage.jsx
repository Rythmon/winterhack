import { useEffect, useMemo, useRef, useState } from 'react';
import L from 'leaflet';
import 'leaflet/dist/leaflet.css';
import { api } from './api';
import { coordsOf, fmtKm, kmFrom, useGeo } from './geo.js';
import LocationBar from './LocationBar.jsx';
import { Banner, Empty, Icon, PageHead, Pill, RouteStops, SkeletonRows, Urgency, fmt, itemLabel } from './ui.jsx';

const DEFAULT_CENTER = [25.4358, 81.8463];
const TILES = 'https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png';
const ATTRIB = '&copy; OpenStreetMap contributors';
const RADII = [5, 10, 25, 50];

const pos = (p) => {
  const c = coordsOf(p);
  return c ? [c.lat, c.lng] : null;
};
const pinIcon = (kind, active) =>
  L.divIcon({
    className: '',
    html: `<div class="pin pin--${kind}${active ? ' pin--active' : ''}"></div>`,
    iconSize: [14, 14],
    iconAnchor: [7, 7],
    popupAnchor: [0, -10],
  });
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
const idOf = (p) => p?.id ?? p?.name;
const matchKey = (m) => m.id ?? `${idOf(m.collectionPoint)}|${idOf(m.shelter)}|${m.itemType}`;

function RouteMap({ matches, selected, origin, hubs: hubList }) {
  const box = useRef(null);
  const map = useRef(null);
  const layer = useRef(null);

  useEffect(() => {
    const m = L.map(box.current, { scrollWheelZoom: false }).setView(DEFAULT_CENTER, 11);
    L.tileLayer(TILES, { attribution: ATTRIB, maxZoom: 19 }).addTo(m);
    layer.current = L.layerGroup().addTo(m);
    map.current = m;
    return () => {
      m.remove();
      map.current = null;
    };
  }, []);

  useEffect(() => {
    const m = map.current;
    const g = layer.current;
    if (!m || !g) return;
    g.clearLayers();

    const hubs = new Map();
    (hubList ?? []).forEach((hub) => {
      if (pos(hub)) hubs.set(idOf(hub), hub);
    });
    const shelters = new Map();
    matches.forEach((x) => {
      if (pos(x.collectionPoint)) hubs.set(idOf(x.collectionPoint), x.collectionPoint);
      if (pos(x.shelter)) shelters.set(idOf(x.shelter), x.shelter);
    });
    const aHub = selected?.collectionPoint;
    const aShelter = selected?.shelter;

    hubs.forEach((h) =>
      L.marker(pos(h), { icon: pinIcon(h.kind === 'DONOR' ? 'donor' : 'hub', aHub && idOf(h) === idOf(aHub)) })
        .bindPopup(`<strong>${esc(h.name)}</strong><br/>${esc(h.address)}<br/><span style="color:#6d7783">${h.kind === 'DONOR' ? 'Donor pickup' : 'Collection hub'}</span>`)
        .addTo(g),
    );
    shelters.forEach((s) =>
      L.marker(pos(s), { icon: pinIcon(s.kind === 'HUB' ? 'hub' : 'shelter', aShelter && idOf(s) === idOf(aShelter)) })
        .bindPopup(`<strong>${esc(s.name)}</strong><br/>${esc(s.address)}<br/><span style="color:#6d7783">${s.kind === 'HUB' ? 'Collection hub' : 'Shelter'}</span>`)
        .addTo(g),
    );
    if (origin) {
      L.marker([origin.lat, origin.lng], { icon: pinIcon('you', false), zIndexOffset: 500 })
        .bindPopup('<strong>You are here</strong>')
        .addTo(g);
    }

    if (selected && pos(aHub) && pos(aShelter)) {
      const line = L.polyline([pos(aHub), pos(aShelter)], { color: '#315f82', weight: 2.5, dashArray: '6 6' }).addTo(g);
      const bounds = line.getBounds();
      if (origin) bounds.extend([origin.lat, origin.lng]);
      m.fitBounds(bounds, { padding: [48, 48], maxZoom: 14 });
    } else {
      const pts = [...hubs.values(), ...shelters.values()].map(pos);
      if (origin) pts.push([origin.lat, origin.lng]);
      if (pts.length) m.fitBounds(L.latLngBounds(pts), { padding: [40, 40], maxZoom: 13 });
    }
  }, [matches, selected, origin, hubList]);

  return (
    <section className="panel map-panel" aria-label="Route map">
      <div className="map-box" ref={box} style={{ height: 430 }} />
      <div className="map-legend">
        <span><i className="pin pin--you" style={{ display: 'inline-block' }} /> You</span>
        <span><i className="pin pin--donor" style={{ display: 'inline-block' }} /> Donor</span>
        <span><i className="pin pin--hub" style={{ display: 'inline-block' }} /> Pickup hub</span>
        <span><i className="pin pin--shelter" style={{ display: 'inline-block' }} /> Shelter</span>
      </div>
      <div className="hub-list">
        <div className="hub-list-head"><strong>Collection hubs</strong><span>{(hubList ?? []).length}</span></div>
        {(hubList ?? []).map((hub) => (
          <div className="hub-row" key={hub.id || hub.name}>
            <i className="pin pin--hub" />
            <div><strong>{hub.name}</strong><small>{hub.address}</small></div>
          </div>
        ))}
      </div>
    </section>
  );
}

export default function VolunteerPage({ contributeOnly = false, currentUserId = null }) {
  const geo = useGeo();
  const [radius, setRadius] = useState(25);
  const [matches, setMatches] = useState(null);
  const [selectedKey, setSelectedKey] = useState(null);
  const [requested, setRequested] = useState(() => new Set());
  const [requesting, setRequesting] = useState(null);
  const [notice, setNotice] = useState(null);
  const [contributionAmounts, setContributionAmounts] = useState({});
  const [takenRuns, setTakenRuns] = useState([]);
  const [completedRuns, setCompletedRuns] = useState(null);
  const [contributionTotals, setContributionTotals] = useState({});
  const [contributing, setContributing] = useState(null);
  const [hubs, setHubs] = useState([]);

  const lat = geo.coords?.lat;
  const lng = geo.coords?.lng;

  useEffect(() => {
    if (contributeOnly) return undefined;
    let live = true;
    const t = setTimeout(() => { if (live) setMatches(null); }, 0);
    api
      .getMatches(lat != null ? { lat, lng, radiusKm: radius } : {})
      .then((d) => live && setMatches(d))
      .catch((e) => {
        if (!live) return;
        setMatches([]);
        setNotice({ kind: 'err', text: e?.message || 'Could not load nearby runs.' });
      });
    return () => {
      live = false;
      clearTimeout(t);
    };
  }, [contributeOnly, lat, lng, radius]);

  useEffect(() => {
    let live = true;
    api.getTakenRuns().then(async (runs) => {
      if (!live) return;
      setTakenRuns(runs);
      const totals = await Promise.all(runs.map(async (run) => [run.id, await api.getContributionSummary(run.id).catch(() => ({ totalPromised: 0, count: 0 }))]));
      if (live) setContributionTotals(Object.fromEntries(totals));
    }).catch((error) => { if (live) setNotice({ kind: 'err', text: error?.message || 'Could not load taken runs.' }); });
    return () => { live = false; };
  }, []);

  useEffect(() => {
    if (contributeOnly) return undefined;
    let live = true;
    api.getCompletedRuns()
      .then((runs) => { if (live) setCompletedRuns(runs); })
      .catch((error) => { if (live) setNotice({ kind: 'err', text: error?.message || 'Could not load completed runs.' }); });
    return () => { live = false; };
  }, [contributeOnly]);

  useEffect(() => {
    let live = true;
    api.getCollectionPoints()
      .then((points) => live && setHubs(points))
      .catch(() => live && setHubs([]));
    return () => { live = false; };
  }, []);

  // Distance from the volunteer to the pickup hub; filter by radius; urgent first, then closest.
  const ranked = useMemo(() => {
    const list = (matches ?? []).map((m) => ({ ...m, pickupKm: kmFrom(geo.coords, m.collectionPoint) }));
    return list
      .filter((m) => m.pickupKm == null || m.pickupKm <= radius)
      .sort((a, b) => b.urgency - a.urgency || (a.pickupKm ?? 1e9) - (b.pickupKm ?? 1e9));
  }, [matches, geo.coords, radius]);

  const areas = useMemo(() => {
    const seen = new Map();
    (hubs ?? []).forEach((hub) => seen.set(idOf(hub), hub));
    (matches ?? []).forEach((m) => m.kind !== 'DONOR_PICKUP' && m.collectionPoint && seen.set(idOf(m.collectionPoint), m.collectionPoint));
    return [...seen.values()];
  }, [matches, hubs]);

  const selected = ranked.find((m) => matchKey(m) === selectedKey) ?? null;
  const nearbyCompleted = (completedRuns ?? [])
    .filter((run) => {
      const pickupKm = kmFrom(geo.coords, run.collectionPoint);
      return pickupKm == null || pickupKm <= radius;
    })
    .sort((a, b) => String(b.updatedAt ?? '').localeCompare(String(a.updatedAt ?? '')));

  async function request(m) {
    const key = matchKey(m);
    setRequesting(key);
    setNotice(null);
    try {
      await api.requestRun(m);
      setRequested((s) => new Set(s).add(key));
      setNotice({
        kind: 'ok',
        text: `Run requested for ${fmt(m.matchableQty)} \u00d7 ${itemLabel(m.itemType)} to ${m.shelter?.name}. It will appear in My runs after manager approval.`,
      });
    } catch (e) {
      setNotice({ kind: 'err', text: e?.message || 'Could not send the request.' });
    } finally {
      setRequesting(null);
    }
  }

  async function contribute(run) {
    setContributing(run.id);
    setNotice(null);
    try {
      await api.promiseContribution(run.id, contributionAmounts[run.id]);
      const summary = await api.getContributionSummary(run.id);
      setContributionTotals((current) => ({ ...current, [run.id]: summary }));
      setContributionAmounts((current) => ({ ...current, [run.id]: '' }));
      setNotice({ kind: 'ok', text: 'Your contribution promise was saved. No payment was collected.' });
    } catch (error) {
      setNotice({ kind: 'err', text: error?.message || 'Could not save your promise.' });
    } finally {
      setContributing(null);
    }
  }

  async function cancelPromise(run) {
    const promise = contributionTotals[run.id]?.myPromise;
    if (!promise) return;
    setContributing(run.id);
    setNotice(null);
    try {
      await api.cancelContribution(run.id, promise.promiseId ?? promise.id);
      const summary = await api.getContributionSummary(run.id);
      setContributionTotals((current) => ({ ...current, [run.id]: summary }));
      setNotice({ kind: 'ok', text: 'Your contribution promise was cancelled.' });
    } catch (error) {
      setNotice({ kind: 'err', text: error?.message || 'Could not cancel your promise.' });
    } finally {
      setContributing(null);
    }
  }

  return (
    <>
      <PageHead
        eyebrow="Nearby runs"
        title={contributeOnly ? 'Runs you can support' : 'Runs you can take'}
        lede={contributeOnly ? 'Promise an amount to support a run. No payment is collected here.' : 'Pick up listed clothes from donors for a hub, or carry hub stock to a shelter. The inventory manager approves run requests.'}
      />

      {!contributeOnly && <LocationBar geo={geo} areas={areas} />}

      {notice && (
        <div style={{ marginBottom: 20 }}>
          <Banner kind={notice.kind} onClose={() => setNotice(null)}>{notice.text}</Banner>
        </div>
      )}

      {takenRuns.length > 0 && <section className="panel" style={{ marginBottom: 20 }} aria-label="Taken runs">
        <div className="panel-head"><div><h2 className="panel-title">Taken runs</h2><div className="row-sub">Deliveries assigned to a volunteer. Donors and other volunteers can promise support.</div></div><span className="panel-meta num">{takenRuns.length}</span></div>
          <ul className="rows">
            {takenRuns.map((run) => <li key={run.id} className="row row--wrap">
              <div className="row-main">
                <div className="row-title"><span className="tag">Taken</span> {fmt(run.quantity ?? run.matchableQty)} × {itemLabel(run.itemType)}</div>
                <RouteStops from={run.collectionPoint} to={run.shelter} />
                <div className="row-sub num">₹{fmt(contributionTotals[run.id]?.totalPromised ?? 0)} promised by {fmt(contributionTotals[run.id]?.count ?? 0)} contributors</div>
              </div>
              <div className="row-end" style={{ display: 'flex', gap: 8, alignItems: 'center' }}>
                {contributionTotals[run.id]?.myPromise && <button type="button" className="btn btn--sm" disabled={contributing === run.id} onClick={() => cancelPromise(run)}>Back off promise</button>}
                {!(currentUserId && String(run.volunteerId) === String(currentUserId)) && <>
                <input className="input" style={{ width: 110 }} type="number" min="1" inputMode="numeric" value={contributionAmounts[run.id] ?? ''} onChange={(event) => setContributionAmounts((current) => ({ ...current, [run.id]: event.target.value }))} placeholder="₹ amount" aria-label={`Promise amount for run ${run.id}`} />
                <button type="button" className="btn btn--sm btn--primary" disabled={contributing === run.id} onClick={() => contribute(run)}>{contributing === run.id ? 'Saving…' : 'Be a contributor'}</button>
                </>}
              </div>
            </li>)}
          </ul>
      </section>}

      {contributeOnly && takenRuns.length === 0 && <div className="panel"><Empty title="No runs to support yet">Approved deliveries will appear here when a volunteer takes a run.</Empty></div>}

      {!contributeOnly && <>

      <div className="toolbar">
        <div>
          <span className="toolbar-label">Within</span>
          <div className="seg" role="group" aria-label="Search radius" style={{ verticalAlign: 'middle' }}>
            {RADII.map((r) => (
              <button key={r} type="button" aria-pressed={radius === r} onClick={() => setRadius(r)}>
                {r} km
              </button>
            ))}
          </div>
        </div>
        <span className="panel-meta num">{matches ? `${ranked.length} run${ranked.length === 1 ? '' : 's'}` : ''}</span>
      </div>

      <div className="split split--wide">
        <div className="split-list-wrap">
          {!matches ? (
            <div className="panel"><SkeletonRows count={3} /></div>
          ) : ranked.length === 0 ? (
            <div className="panel">
              <Empty title="Nothing within range">Try a wider radius, or choose a different area above.</Empty>
            </div>
          ) : (
            <ol className="match-list">
              {ranked.map((m, i) => {
                const key = matchKey(m);
                const active = selectedKey === key;
                const sent = requested.has(key) || m.requestStatus;
                return (
                  <li key={key} className="match" aria-current={active} onClick={() => setSelectedKey(key)}>
                    <div className="match-top">
                      <span>
                        {m.kind === 'DONOR_PICKUP' && <span className="tag">Donor → hub</span>}
                        {m.kind === 'HUB_TO_NEED' && <span className="tag">Hub → need</span>}
                        <span className="match-rank num">{String(i + 1).padStart(2, '0')}</span>
                        <span className="match-item">{itemLabel(m.itemType)}</span>
                      </span>
                      <Urgency level={m.urgency} />
                    </div>

                    <div className="match-metrics">
                      <div>
                        <div className="metric-val num">{fmt(m.matchableQty)}</div>
                        <div className="metric-cap">Matchable</div>
                      </div>
                      <div>
                        <div className="metric-val num">
                          {m.pickupKm != null ? fmtKm(m.pickupKm) : '\u2013'}
                          <span className="metric-unit">km</span>
                        </div>
                        <div className="metric-cap">To pickup</div>
                      </div>
                      <div>
                        <div className="metric-val num">
                          {m.distanceKm == null ? '–' : Number(m.distanceKm).toFixed(1)}
                          <span className="metric-unit">km</span>
                        </div>
                        <div className="metric-cap">Run</div>
                      </div>
                    </div>

                    <div className="route">
                      <div className="route-rail"><i /><b /><i className="end" /></div>
                      <div className="route-stops">
                        <div>
                          <div className="route-stop-name">{m.collectionPoint?.name}</div>
                          <div className="route-stop-addr">{m.collectionPoint?.address}</div>
                        </div>
                        <div>
                          <div className="route-stop-name">{m.shelter?.name}</div>
                          <div className="route-stop-addr">{m.shelter?.address}</div>
                        </div>
                      </div>
                    </div>

                    <div className="match-actions">
                      <button
                        type="button"
                        className={`btn btn--sm${active ? ' btn--ink' : ''}`}
                        onClick={(e) => {
                          e.stopPropagation();
                          setSelectedKey(key);
                        }}
                      >
                        {active ? 'Route selected' : 'Select route'}
                      </button>
                      {!contributeOnly && (sent ? (
                        <Pill tone="warn">{typeof sent === 'string' ? sent.toLowerCase().replace(/^./, (c) => c.toUpperCase()) : 'Requested'}</Pill>
                      ) : (
                        <button
                          type="button"
                          className="btn btn--sm btn--primary"
                          disabled={requesting === key}
                          onClick={(e) => {
                            e.stopPropagation();
                            request(m);
                          }}
                        >
                          {requesting === key ? 'Requesting\u2026' : 'Request this run'} <Icon name="arrow" size={14} />
                        </button>
                      ))}
                    </div>
                  </li>
                );
              })}
            </ol>
          )}
        </div>

        <RouteMap matches={ranked} selected={selected} origin={geo.coords} hubs={hubs} />
      </div>
      <section className="panel" style={{ marginTop: 20 }} aria-label="Completed nearby runs">
        <div className="panel-head"><div><h2 className="panel-title">Completed nearby runs</h2><div className="row-sub">Verified deliveries within the selected search radius.</div></div><span className="panel-meta num">{completedRuns ? fmt(nearbyCompleted.length) : '–'}</span></div>
        {!completedRuns ? <SkeletonRows count={2} /> : nearbyCompleted.length === 0 ? (
          <Empty title="No completed runs nearby">Completed deliveries will appear here after manager verification.</Empty>
        ) : <ul className="rows rows--stack">{nearbyCompleted.map((run) => <li key={run.id} className="row row--wrap">
          <div className="row-main">
            <div className="row-title">{fmt(run.quantity)} × {itemLabel(run.itemType)}</div>
            <RouteStops from={run.collectionPoint} to={run.shelter} />
          </div>
          <span className="tag">Completed</span>
        </li>)}</ul>}
      </section>
      </>}
    </>
  );
}

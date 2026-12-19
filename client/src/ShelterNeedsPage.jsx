import { useState } from 'react';
import { api, canonicalFlowEnabled } from './api';
import { Banner, Empty, Icon, ITEM_TYPES, PageHead, SkeletonRows, StatusPill, Urgency, fmt, itemLabel, useLoad } from './ui.jsx';

export default function ShelterNeedsPage({ volunteerOnly = false }) {
  const { data: shelters, error } = useLoad(() => (volunteerOnly || canonicalFlowEnabled ? [] : api.getShelters()), [volunteerOnly]);
  const [selId, setSelId] = useState(null);
  const [view, setView] = useState('list');
  const [form, setForm] = useState({ itemType: 'BLANKET', needed: 50 });
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState(null);
  const sel = (shelters ?? []).find((s) => String(s.id) === String(selId)) ?? null;
  const { data: needs, reload } = useLoad(() => (sel ? api.getShelterNeeds(sel.id) : []), [sel?.id]);

  const needed = Number(form.needed);
  const valid = Number.isInteger(needed) && needed >= 1 && needed <= 10000;

  async function save(e) {
    e.preventDefault();
    if (!sel || !valid) return;
    setBusy(true);
    setNotice(null);
    try {
      await api.saveShelterNeed(sel.id, { itemType: form.itemType, needed });
      setNotice({ kind: 'ok', text: `Request saved: ${fmt(needed)} \u00d7 ${itemLabel(form.itemType)} for ${sel.name}.` });
      reload();
    } catch (err) {
      setNotice({ kind: 'err', text: err?.message || 'The request could not be saved.' });
    } finally {
      setBusy(false);
    }
  }

  const { data: communityNeeds, reload: reloadCommunityNeeds } = useLoad(() => api.getCommunityRequests(), []);
  const [communityForm, setCommunityForm] = useState({ title: '', address: '', itemType: 'BLANKET', quantity: 10, urgency: 3, latitude: '', longitude: '' });

  async function saveCommunityNeed(e) {
    e.preventDefault();
    const quantity = Number(communityForm.quantity);
    if (!communityForm.title.trim() || !communityForm.address.trim() || quantity < 1) return;
    const latitude = communityForm.latitude === '' ? null : Number(communityForm.latitude);
    const longitude = communityForm.longitude === '' ? null : Number(communityForm.longitude);
    if (canonicalFlowEnabled && (latitude == null || longitude == null || !Number.isFinite(latitude) || !Number.isFinite(longitude) || Math.abs(latitude) > 90 || Math.abs(longitude) > 180 || (latitude === 0 && longitude === 0))) {
      setNotice({ kind: 'err', text: 'Enter valid destination latitude and longitude so the delivery can be planned.' });
      return;
    }
    try {
      const need = await api.createCommunityRequest({
        title: communityForm.title.trim(), address: communityForm.address.trim(), itemType: communityForm.itemType,
        quantity, urgency: Number(communityForm.urgency), latitude, longitude,
      });
      reloadCommunityNeeds();
      setCommunityForm({ title: '', address: '', itemType: 'BLANKET', quantity: 10, urgency: 3, latitude: '', longitude: '' });
      setNotice({ kind: 'ok', text: `Shelter need raised: ${fmt(quantity)} × ${itemLabel(need.itemType)} at ${need.address}.` });
    } catch (err) {
      setNotice({ kind: 'err', text: err?.message || 'The community request could not be saved.' });
    }
  }

  return (
    <>
      <PageHead eyebrow="Shelters" title={volunteerOnly ? 'Raise a shelter request' : 'What each shelter needs'} lede={volunteerOnly ? 'Tell us where clothes are needed and how many. Volunteers can then find this destination in Nearby runs.' : canonicalFlowEnabled ? 'Volunteer-raised shelter needs are listed here. Distribution is planned from confirmed hub stock.' : "Create or update a shelter's request. Volunteers see these as runs once stock is available."} />
      {error && <div style={{ marginBottom: 20 }}><Banner kind="err">{error}</Banner></div>}
      {notice && <div style={{ marginBottom: 20 }}><Banner kind={notice.kind} onClose={() => setNotice(null)}>{notice.text}</Banner></div>}

      {(volunteerOnly || !canonicalFlowEnabled) && <section className="panel" style={{ marginBottom: 20 }}>
        <div className="panel-head"><div><h2 className="panel-title">Raise a request for a shelter</h2><div className="row-sub">Enter a shelter or relief location, even if it is not listed yet.</div></div></div>
        <form className="panel-body form" onSubmit={saveCommunityNeed}>
          <div className="form-row">
            <div className="field"><label className="label" htmlFor="need-title">Shelter name</label><input id="need-title" className="input" value={communityForm.title} onChange={(e) => setCommunityForm((f) => ({ ...f, title: e.target.value }))} placeholder="Night shelter near station" required /></div>
            <div className="field"><label className="label" htmlFor="need-address">Location address</label><input id="need-address" className="input" value={communityForm.address} onChange={(e) => setCommunityForm((f) => ({ ...f, address: e.target.value }))} placeholder="Address or landmark" required /></div>
          </div>
          {canonicalFlowEnabled && <div className="form-row">
            <div className="field"><label className="label" htmlFor="need-latitude">Destination latitude</label><input id="need-latitude" className="input num" type="number" step="any" min="-90" max="90" value={communityForm.latitude} onChange={(e) => setCommunityForm((f) => ({ ...f, latitude: e.target.value }))} required /></div>
            <div className="field"><label className="label" htmlFor="need-longitude">Destination longitude</label><input id="need-longitude" className="input num" type="number" step="any" min="-180" max="180" value={communityForm.longitude} onChange={(e) => setCommunityForm((f) => ({ ...f, longitude: e.target.value }))} required /></div>
          </div>}
          <div className="form-row">
            <div className="field"><label className="label" htmlFor="need-item">Item needed</label><select id="need-item" className="select" value={communityForm.itemType} onChange={(e) => setCommunityForm((f) => ({ ...f, itemType: e.target.value }))}>{ITEM_TYPES.map((item) => <option key={item} value={item}>{itemLabel(item)}</option>)}</select></div>
            <div className="field"><label className="label" htmlFor="need-quantity">Quantity needed</label><input id="need-quantity" className="input num" type="number" min="1" value={communityForm.quantity} onChange={(e) => setCommunityForm((f) => ({ ...f, quantity: e.target.value }))} required /></div>
          </div>
          <div className="form-actions"><button className="btn btn--primary" type="submit">Raise request</button></div>
        </form>
      </section>}

      {communityNeeds?.length > 0 && <section className="panel" style={{ marginBottom: 20 }}><div className="panel-head"><h2 className="panel-title">Volunteer-raised requests</h2></div><ul className="rows">{communityNeeds.map((need) => <li key={need.id} className="row"><div className="row-main"><div className="row-title">{need.title}</div><div className="row-sub">{need.address} · {need.quantity} × {itemLabel(need.itemType)}</div></div><Urgency level={need.urgency} /></li>)}</ul></section>}

      {!volunteerOnly && !canonicalFlowEnabled && <div className="master" data-view={view}>
        <section className="panel master-list" aria-label="Shelters">
          {!shelters ? <SkeletonRows /> : shelters.length === 0 ? <Empty title="No shelters" /> : (
            <ul className="rows rows--select">
              {shelters.map((s) => (
                <li key={s.id}>
                  <button type="button" className="select-row" aria-current={String(s.id) === String(selId)} onClick={() => { setSelId(s.id); setView('detail'); setNotice(null); }}>
                    <span className="row-main"><span className="row-title">{s.name}</span><span className="row-sub">{s.address}{s.clusterId ? ` \u00b7 Cluster ${s.clusterId}` : ''}</span></span>
                    {s.urgency != null && <span className="row-end"><Urgency level={s.urgency} /></span>}
                  </button>
                </li>
              ))}
            </ul>
          )}
        </section>

        <section className="panel master-detail" aria-label="Shelter requests">
          <button type="button" className="btn btn--ghost btn--sm back-btn" onClick={() => setView('list')}><Icon name="back" size={15} /> All shelters</button>
          {!sel ? <Empty title="Select a shelter">Choose a shelter to see and edit its requests.</Empty> : (
            <>
              <div className="panel-head"><div><h2 className="panel-title">{sel.name}</h2><div className="row-sub">{sel.address}{sel.clusterId ? ` \u00b7 Cluster ${sel.clusterId}` : ' \u00b7 Unclustered'}</div></div></div>
              {!needs ? <SkeletonRows count={3} /> : needs.length === 0 ? <Empty title="No requests yet">Add the first one below.</Empty> : (
                <ul className="needs">
                  {needs.map((n) => {
                    const pct = n.needed ? Math.min(100, Math.round((Number(n.fulfilled) / Number(n.needed)) * 100)) : 0;
                    return (
                      <li key={n.id ?? n.itemType} className="need">
                        <div className="need-top"><span className="row-title">{itemLabel(n.itemType)}</span><StatusPill status={n.status} /></div>
                        <div className="progress" role="progressbar" aria-valuenow={pct} aria-valuemin={0} aria-valuemax={100} aria-label={`${itemLabel(n.itemType)} fulfilled`}><i style={{ width: `${pct}%` }} /></div>
                        <div className="need-nums">
                          <span><strong className="num">{fmt(n.remainingNeed)}</strong> still needed</span>
                          <span className="muted num">{fmt(n.fulfilled)} of {fmt(n.needed)} filled</span>
                        </div>
                      </li>
                    );
                  })}
                </ul>
              )}

              <form className="panel-body form form--inline-top" onSubmit={save} noValidate>
                <h3 className="subhead">Create or update a request</h3>
                {notice && <Banner kind={notice.kind} onClose={() => setNotice(null)}>{notice.text}</Banner>}
                <div className="form-row">
                  <div className="field">
                    <label className="label" htmlFor="sn-item">Item type</label>
                    <select id="sn-item" className="select" value={form.itemType} onChange={(e) => setForm((f) => ({ ...f, itemType: e.target.value }))}>
                      {ITEM_TYPES.map((t) => <option key={t} value={t}>{itemLabel(t)}</option>)}
                    </select>
                  </div>
                  <div className="field">
                    <label className="label" htmlFor="sn-needed">Needed <span className="hint">1 &ndash; 10,000</span></label>
                    <input id="sn-needed" className="input num" type="number" inputMode="numeric" min={1} max={10000} value={form.needed} onChange={(e) => setForm((f) => ({ ...f, needed: e.target.value }))} aria-invalid={!valid} />
                  </div>
                </div>
                <div className="form-actions"><button type="submit" className="btn btn--primary" disabled={busy || !valid}>{busy ? 'Saving\u2026' : 'Save request'}</button></div>
              </form>
            </>
          )}
        </section>
      </div>}
    </>
  );
}

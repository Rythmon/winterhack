import { useCallback, useEffect, useMemo, useState } from 'react';
import { api, canonicalFlowEnabled } from './api';
import { coordsOf, fmtKm, kmFrom, useGeo } from './geo.js';
import LocationBar from './LocationBar.jsx';
import { Banner, Empty, ITEM_TYPES, PageHead, fmt, itemLabel } from './ui.jsx';

const MAX_NOTE = 200;
const INITIAL = { collectionPointId: '', itemType: 'BLANKET', quantity: 1, pickupNote: '', exactAddress: '', photo: '', requestId: '', shortageId: '' };

export default function DonatePage() {
  const geo = useGeo();
  const [points, setPoints] = useState([]);
  const [nearbyReqs, setNearbyReqs] = useState([]);
  const [shortages, setShortages] = useState([]);
  const [shortageError, setShortageError] = useState('');
  const [form, setForm] = useState(INITIAL);
  const [touchedHub, setTouchedHub] = useState(false);
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState(null); // { kind: 'ok' | 'err', text }
  const [photoPreview, setPhotoPreview] = useState('');
  const [showExactLocation, setShowExactLocation] = useState(false);

  useEffect(() => {
    let live = true;
    api
      .getCollectionPoints()
      .then((p) => live && setPoints(p))
      .catch((e) => live && setResult({ kind: 'err', text: e?.message || 'Could not load collection points.' }));
    return () => {
      live = false;
    };
  }, []);

  // Nearest first (falls back to the API order when location is unknown).
  const sorted = useMemo(() => {
    const withKm = points.map((p) => ({ ...p, km: kmFrom(geo.coords, p) }));
    return withKm.sort((a, b) => (a.km ?? 1e9) - (b.km ?? 1e9));
  }, [points, geo.coords]);

  const effectiveCpId = touchedHub
    ? form.collectionPointId
    : (sorted[0]?.id != null ? String(sorted[0].id) : form.collectionPointId);

  const selectedHub = useMemo(
    () => sorted.find((p) => String(p.id) === effectiveCpId) ?? sorted[0] ?? null,
    [sorted, effectiveCpId],
  );
  const origin = geo.coords ?? coordsOf(selectedHub);
  const showShortages = canonicalFlowEnabled || localStorage.getItem('blanket-run-demo') === 'true';

  useEffect(() => {
    if (!showShortages) return undefined;
    let live = true;
    api.getShortages()
      .then((list) => { if (live) setShortages(list); })
      .catch((error) => { if (live) setShortageError(error?.message || 'Could not load current shortages.'); });
    return () => { live = false; };
  }, [showShortages]);

  const loadNearbyRequests = useCallback(() => {
    return api
      .getNearbyDonationRequests({ lat: origin?.latitude, lng: origin?.longitude })
      .then((list) => setNearbyReqs(list))
      .catch(() => {});
  }, [origin?.latitude, origin?.longitude]);

  useEffect(() => {
    if (showShortages) return;
    loadNearbyRequests();
  }, [loadNearbyRequests, showShortages]);

  const linkedReq = nearbyReqs.find((r) => r.id === form.requestId) ?? null;
  const linkedShortage = shortages.find((s) => String(s.id ?? s.needId) === String(form.shortageId)) ?? null;

  const set = (k) => (e) => {
    if (k === 'collectionPointId') setTouchedHub(true);
    setForm((f) => ({ ...f, [k]: e.target.value }));
  };
  const qty = Number(form.quantity);
  const qtyValid = Number.isInteger(qty) && qty >= 1 && qty <= 10000;
  const latitude = geo.coords?.lat ?? null;
  const longitude = geo.coords?.lng ?? null;
  const nearestId = sorted[0]?.km != null ? String(sorted[0].id) : null;

  const handlePhoto = (event) => {
    const file = event.target.files?.[0];
    if (!file) return;
    if (file.size > 3 * 1024 * 1024) {
      setResult({ kind: 'err', text: 'Choose a photo smaller than 3 MB.' });
      return;
    }
    const reader = new FileReader();
    reader.onload = () => {
      setPhotoPreview(String(reader.result));
      setForm((f) => ({ ...f, photo: String(reader.result) }));
    };
    reader.readAsDataURL(file);
  };

  async function submit(e) {
    e.preventDefault();
    if (!qtyValid || !effectiveCpId) return;
    setBusy(true);
    setResult(null);
    try {
      await api.createDonation({
        collectionPointId: effectiveCpId,
        itemType: form.itemType,
        quantity: qty,
        requestId: form.requestId || null,
        shortageId: form.shortageId || null,
        pickupNote: [form.pickupNote.trim(), form.exactAddress.trim()].filter(Boolean).join(' · '),
        ...(form.requestId ? { requestId: form.requestId } : {}),
        latitude,
        longitude,
        photo: form.photo,
      });
      const hub = sorted.find((p) => String(p.id) === effectiveCpId);
      setResult({
        kind: 'ok',
        text: `${qty} \u00d7 ${itemLabel(form.itemType)} logged for ${hub?.name ?? 'the hub'}. The inventory manager will confirm once it arrives.`,
      });
      setForm((f) => ({ ...INITIAL, collectionPointId: effectiveCpId || f.collectionPointId }));
      setPhotoPreview('');
      if (showShortages) api.getShortages().then(setShortages).catch(() => {});
      else loadNearbyRequests();
    } catch (err) {
      setResult({ kind: 'err', text: err?.message || 'The donation could not be saved. Try again.' });
    } finally {
      setBusy(false);
    }
  }

  return (
    <>
      <PageHead
        eyebrow="Donate"
        title="Give to a hub near you"
        lede="Choose what you are dropping off. Your items are added to the nearest collection point once its inventory manager confirms receipt."
      />

      <LocationBar geo={geo} areas={points} />

      <div className="donation-route" aria-label="Donation route">
        <div><span>1</span><strong>Donor</strong><small>You submit from {geo.coords ? 'your location' : 'your area'}</small></div>
        <i>→</i>
        <div><span>2</span><strong>Collection hub</strong></div>
        <i>→</i>
        <div><span>3</span><strong>Shelter</strong><small>Matched after confirmation</small></div>
      </div>

      <div className="donate-grid">
        <form className="panel" onSubmit={submit} noValidate>
          <div className="panel-body form">
            {result && (
              <Banner kind={result.kind} onClose={() => setResult(null)}>
                {result.text}
              </Banner>
            )}
              {linkedReq && (
              <Banner kind="ok" onClose={() => setForm((f) => ({ ...f, requestId: '' }))}>
                Linked to volunteer request in <strong>{linkedReq.locality}</strong> ({itemLabel(linkedReq.itemType)}).
              </Banner>
            )}
              {linkedShortage && <Banner kind="ok" onClose={() => setForm((f) => ({ ...f, shortageId: '' }))}>
                Listing for <strong>{linkedShortage.destinationName ?? linkedShortage.locality}</strong> shortage. Hub stock updates after manager confirmation.
              </Banner>}

            <div className="field">
              <label className="label" htmlFor="cp">
                Collection point
                {nearestId && form.collectionPointId === nearestId && <span className="tag">Nearest</span>}
              </label>
              <select id="cp" className="select" value={effectiveCpId} onChange={set('collectionPointId')} required>
                {sorted.length === 0 && <option value="">Loading&hellip;</option>}
                {sorted.map((p) => (
                  <option key={p.id} value={p.id}>
                    {p.name}
                    {p.km != null ? ` \u00b7 ${fmtKm(p.km)} km` : ''} &mdash; {p.address}
                  </option>
                ))}
              </select>
            </div>

            <fieldset className="field" style={{ border: 0, padding: 0, margin: 0 }}>
              <legend className="label" style={{ marginBottom: 6 }}>Item type</legend>
              <div className="choice-list">
                {ITEM_TYPES.map((t) => (
                  <label key={t} className="choice">
                    <input type="radio" name="itemType" value={t} checked={form.itemType === t} onChange={set('itemType')} />
                    <span>{itemLabel(t)}</span>
                  </label>
                ))}
              </div>
            </fieldset>

            <div className="form-row">
              <div className="field">
                <label className="label" htmlFor="qty">
                  Quantity <span className="hint">1 &ndash; 10,000</span>
                </label>
                <input
                  id="qty"
                  className="input num"
                  type="number"
                  inputMode="numeric"
                  min={1}
                  max={10000}
                  value={form.quantity}
                  onChange={set('quantity')}
                  aria-invalid={!qtyValid}
                />
                {!qtyValid && <span className="hint" style={{ color: 'var(--crit)' }}>Enter a whole number from 1 to 10,000.</span>}
              </div>
            </div>

            <div className="field">
              <label className="label" htmlFor="note">
                Drop-off note <span className="hint num">{form.pickupNote.length}/{MAX_NOTE}</span>
              </label>
              <textarea
                id="note"
                className="textarea"
                maxLength={MAX_NOTE}
                value={form.pickupNote}
                onChange={set('pickupNote')}
                placeholder="When you plan to arrive, or anything the manager should know"
              />
            </div>

            <div className="location-details">
              <div className="location-actions">
                <button type="button" className="btn btn--sm" onClick={() => geo.request?.()}>
                  Use my current location
                </button>
                <button type="button" className="btn btn--sm btn--ghost" onClick={() => setShowExactLocation((value) => !value)}>
                  {showExactLocation ? 'Hide exact details' : 'Fill exact details'}
                </button>
              </div>
              {geo.coords && <p className="hint">Current location: {geo.coords.lat.toFixed(5)}, {geo.coords.lng.toFixed(5)}</p>}
              {showExactLocation && (
                <div className="form-row">
                  <div className="field" style={{ gridColumn: '1 / -1' }}>
                    <label className="label" htmlFor="exact-address">Exact address or landmark <span className="hint">Optional</span></label>
                    <input id="exact-address" className="input" type="text" value={form.exactAddress} onChange={set('exactAddress')} placeholder="House number, landmark, floor, gate, or pickup address" />
                  </div>
                </div>
              )}
            </div>

            <div className="field">
              <label className="label" htmlFor="donation-photo">Inventory photo</label>
              <input id="donation-photo" className="input" type="file" accept="image/*" onChange={handlePhoto} />
              {photoPreview && <img className="donation-photo-preview" src={photoPreview} alt="Donation inventory preview" />}
            </div>

            <div className="field">
              <input
                id="exact-location"
                type="checkbox"
                className="toggle"
                checked={showExactLocation}
                onChange={(e) => setShowExactLocation(e.target.checked)}
              />
              <label className="label" htmlFor="exact-location">
                Share exact location
                <span className="hint">Enable to share your precise location coordinates.</span>
              </label>
            </div>

            <div className="form-actions">
              <button type="submit" className="btn btn--primary" disabled={busy || !qtyValid || !effectiveCpId}>
                {busy ? 'Submitting\u2026' : 'Submit donation'}
              </button>
            </div>
          </div>
        </form>

        <aside className="panel">
          <div className="panel-head">
            <h2 className="panel-title">What happens next</h2>
          </div>
          <div className="panel-body">
            <ol className="steps">
              <li><div><strong>You drop items at the hub</strong>Bring them to the collection point you chose.</div></li>
              <li><div><strong>The inventory manager confirms</strong>Confirmed items join the hub&rsquo;s available stock.</div></li>
              <li><div><strong>A volunteer delivers</strong>Track it under My donations until it reaches a shelter.</div></li>
            </ol>
          </div>
        </aside>
      </div>

      {showShortages && <section className="panel" style={{ marginTop: 24 }} aria-label="Clothing shortages">
        <div className="panel-head">
          <div><h2 className="panel-title">Clothing needed</h2><div className="row-sub">Open shortages at shelters and relief locations. Listed items join hub stock after manager confirmation.</div></div>
          <span className="panel-meta num">{shortages.length} open</span>
        </div>
        {shortageError && <div className="panel-body"><Banner kind="err">{shortageError}</Banner></div>}
        {shortages.length === 0 ? <Empty title="No open shortages">New needs will appear here after distribution planning.</Empty> : (
          <ul className="rows">
            {shortages.map((need) => {
              const quantity = Number(need.unmetQty ?? 0);
              return <li key={need.id ?? need.needId} className="row row--wrap">
                <div className="row-main">
                  <strong>{need.destinationName ?? need.locality ?? 'Relief location'}</strong>
                  <div className="row-sub">{need.locality ?? need.address ?? ''} · {fmt(quantity)} × {itemLabel(need.itemType)} needed</div>
                </div>
                <button type="button" className="btn btn--sm btn--primary" onClick={() => {
                  setForm((f) => ({ ...f, itemType: need.itemType, quantity: Math.min(10000, Math.max(1, quantity)), requestId: '', shortageId: need.id ?? need.needId }));
                  window.scrollTo({ top: 0, behavior: 'smooth' });
                }}>List these items</button>
              </li>;
            })}
          </ul>
        )}
      </section>}

      {!showShortages && <section className="panel" style={{ marginTop: 24 }} aria-label="Requests near you">
        <div className="panel-head">
          <h2 className="panel-title">Requests near you</h2>
          <span className="panel-meta num">{nearbyReqs.length} approved</span>
        </div>
        {nearbyReqs.length === 0 ? (
          <Empty title="No nearby requests right now">Approved volunteer requests in your area will appear here.</Empty>
        ) : (
          <ul className="needs">
            {nearbyReqs.map((r) => {
              const donated = Number(r.donated || 0);
              const quantity = Number(r.quantity || 1);
              const remaining = Math.max(0, quantity - donated);
              const pct = Math.min(100, Math.round((donated / quantity) * 100));
              const prefillQty = Math.min(10000, Math.max(1, remaining || 1));
              return (
                <li key={r.id} className="need">
                  <div className="need-top">
                    <div>
                      <div className="row-title">
                        {r.locality} &middot; {itemLabel(r.itemType)}
                      </div>
                      <div className="row-sub">
                        {r.distanceKm != null ? `${fmtKm(r.distanceKm)} km away \u00b7 ` : ''}
                        <span className="num">{fmt(remaining)}</span> remaining
                      </div>
                    </div>
                    <button
                      type="button"
                      className="btn btn--sm btn--primary"
                      onClick={() => {
                        setForm((f) => ({
                          ...f,
                          itemType: r.itemType,
                          quantity: prefillQty,
                          requestId: r.id,
                        }));
                        window.scrollTo({ top: 0, behavior: 'smooth' });
                      }}
                    >
                      Donate to this request
                    </button>
                  </div>
                  <div className="need-nums num">
                    <span>{fmt(donated)} donated</span>
                    <span className="muted">{fmt(quantity)} requested ({pct}%)</span>
                  </div>
                  <div className="progress" role="progressbar" aria-valuenow={pct} aria-valuemin={0} aria-valuemax={100}>
                    <i style={{ width: `${pct}%` }} />
                  </div>
                  {r.note && <div className="note">{r.note}</div>}
                </li>
              );
            })}
          </ul>
        )}
      </section>}
    </>
  );
}

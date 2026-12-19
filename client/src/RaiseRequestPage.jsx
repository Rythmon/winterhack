import { useEffect, useMemo, useState } from 'react';
import { api } from './api';
import { coordsOf, useGeo } from './geo.js';
import LocationBar from './LocationBar.jsx';
import { Banner, Empty, ITEM_TYPES, PageHead, SkeletonRows, StatusPill, fmt, itemLabel, timeAgo } from './ui.jsx';

const MAX_NOTE = 200;
const INITIAL = { locality: '', itemType: 'BLANKET', quantity: 10, note: '' };

export default function RaiseRequestPage() {
  const geo = useGeo();
  const [points, setPoints] = useState([]);
  const [requests, setRequests] = useState(null);
  const [form, setForm] = useState(INITIAL);
  const [touchedLocality, setTouchedLocality] = useState(false);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState(null);

  useEffect(() => {
    let live = true;
    Promise.all([
      api.getCollectionPoints().catch(() => []),
      api.getMyDonationRequests().catch(() => []),
    ]).then(([pts, mine]) => {
      if (!live) return;
      setPoints(pts);
      setRequests(mine);
    });
    return () => {
      live = false;
    };
  }, []);

  const localities = useMemo(() => {
    const seen = new Set();
    return points.filter((p) => {
      const name = (p.name || '').trim();
      if (!name || seen.has(name)) return false;
      seen.add(name);
      return true;
    });
  }, [points]);

  const effectiveLocality = touchedLocality
    ? form.locality
    : (localities[0]?.name ?? form.locality);

  const set = (k) => (e) => {
    if (k === 'locality') setTouchedLocality(true);
    setForm((f) => ({ ...f, [k]: e.target.value }));
  };

  const qty = Number(form.quantity);
  const qtyValid = Number.isInteger(qty) && qty >= 1 && qty <= 10000;

  async function submit(e) {
    e.preventDefault();
    if (!qtyValid || !effectiveLocality || busy) return;
    setBusy(true);
    setNotice(null);
    try {
      const selectedHub = localities.find((p) => p.name === effectiveLocality);
      const pin = geo.coords ?? coordsOf(selectedHub);
      const created = await api.createDonationRequest({
        locality: effectiveLocality,
        itemType: form.itemType,
        quantity: qty,
        note: form.note.trim(),
        ...(pin ? { latitude: pin.latitude, longitude: pin.longitude } : {}),
      });
      setRequests((prev) => [created, ...(prev ?? [])]);
      setNotice({
        kind: 'ok',
        text: `Request for ${fmt(qty)} \u00d7 ${itemLabel(form.itemType)} in ${effectiveLocality} submitted for manager approval.`,
      });
      setForm((f) => ({ ...INITIAL, locality: effectiveLocality || f.locality }));
    } catch (err) {
      setNotice({ kind: 'err', text: err?.message || 'Could not raise this request. Try again.' });
    } finally {
      setBusy(false);
    }
  }

  return (
    <>
      <PageHead
        eyebrow="Volunteer"
        title="Raise a donation request"
        lede="Ask donors nearby for blankets or warm clothing needed in an area. Once approved, donors can give directly to your request."
      />

      <LocationBar geo={geo} areas={points} />

      <div className="donate-grid">
        <form className="panel" onSubmit={submit} noValidate>
          <div className="panel-body form">
            {notice && (
              <Banner kind={notice.kind} onClose={() => setNotice(null)}>
                {notice.text}
              </Banner>
            )}

            <div className="field">
              <label className="label" htmlFor="req-locality">Locality</label>
              <select
                id="req-locality"
                className="select"
                value={effectiveLocality}
                onChange={set('locality')}
                required
              >
                {localities.length === 0 && <option value="">Loading areas&hellip;</option>}
                {localities.map((p) => (
                  <option key={p.id ?? p.name} value={p.name}>
                    {p.name}{p.address ? ` \u2014 ${p.address}` : ''}
                  </option>
                ))}
              </select>
            </div>

            <fieldset className="field" style={{ border: 0, padding: 0, margin: 0 }}>
              <legend className="label" style={{ marginBottom: 6 }}>Item type</legend>
              <div className="choice-list">
                {ITEM_TYPES.map((t) => (
                  <label key={t} className="choice">
                    <input
                      type="radio"
                      name="reqItemType"
                      value={t}
                      checked={form.itemType === t}
                      onChange={set('itemType')}
                    />
                    <span>{itemLabel(t)}</span>
                  </label>
                ))}
              </div>
            </fieldset>

            <div className="form-row">
              <div className="field">
                <label className="label" htmlFor="req-qty">
                  Quantity <span className="hint">1 &ndash; 10,000</span>
                </label>
                <input
                  id="req-qty"
                  className="input num"
                  type="number"
                  inputMode="numeric"
                  min={1}
                  max={10000}
                  value={form.quantity}
                  onChange={set('quantity')}
                  aria-invalid={!qtyValid}
                />
                {!qtyValid && (
                  <span className="hint" style={{ color: 'var(--crit)' }}>
                    Enter a whole number from 1 to 10,000.
                  </span>
                )}
              </div>
            </div>

            <div className="field">
              <label className="label" htmlFor="req-note">
                Note <span className="hint num">{form.note.length}/{MAX_NOTE}</span>
              </label>
              <textarea
                id="req-note"
                className="textarea"
                maxLength={MAX_NOTE}
                value={form.note}
                onChange={set('note')}
                placeholder="Where in the locality items are needed or urgency details"
              />
            </div>

            <div className="form-actions">
              <button type="submit" className="btn btn--primary" disabled={busy || !qtyValid || !effectiveLocality}>
                {busy ? 'Submitting\u2026' : 'Submit request'}
              </button>
            </div>
          </div>
        </form>

        <section className="panel" aria-label="My requests">
          <div className="panel-head">
            <h2 className="panel-title">My requests</h2>
            <span className="panel-meta num">{requests ? `${requests.length} total` : ''}</span>
          </div>
          {!requests ? (
            <SkeletonRows count={3} />
          ) : requests.length === 0 ? (
            <Empty title="No requests raised yet">Requests you submit will appear here with their approval and donation progress.</Empty>
          ) : (
            <ul className="needs">
              {requests.map((r) => {
                const donated = Number(r.donated || 0);
                const quantity = Number(r.quantity || 1);
                const pct = Math.min(100, Math.round((donated / quantity) * 100));
                return (
                  <li key={r.id} className="need">
                    <div className="need-top">
                      <div>
                        <div className="row-title">
                          <span className="num">{fmt(quantity)}</span> &times; {itemLabel(r.itemType)}
                        </div>
                        <div className="row-sub">
                          {r.locality}
                          {r.createdAt ? ` \u00b7 ${timeAgo(r.createdAt)}` : ''}
                        </div>
                      </div>
                      <StatusPill status={r.status} />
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
        </section>
      </div>
    </>
  );
}

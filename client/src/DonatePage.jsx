import { useEffect, useMemo, useState } from 'react';
import { api } from './api';
import { fmtKm, kmFrom, useGeo } from './geo.js';
import LocationBar from './LocationBar.jsx';
import { Banner, ITEM_TYPES, PageHead, itemLabel } from './ui.jsx';

const MAX_NOTE = 200;
const INITIAL = { collectionPointId: '', itemType: 'BLANKET', quantity: 1, pickupNote: '' };

export default function DonatePage() {
  const geo = useGeo();
  const [points, setPoints] = useState([]);
  const [form, setForm] = useState(INITIAL);
  const [touchedHub, setTouchedHub] = useState(false);
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState(null); // { kind: 'ok' | 'err', text }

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

  // Preselect the nearest hub until the donor picks one themselves.
  useEffect(() => {
    if (!sorted.length || touchedHub) return;
    setForm((f) => ({ ...f, collectionPointId: String(sorted[0].id) }));
  }, [sorted, touchedHub]);

  const set = (k) => (e) => {
    if (k === 'collectionPointId') setTouchedHub(true);
    setForm((f) => ({ ...f, [k]: e.target.value }));
  };
  const qty = Number(form.quantity);
  const qtyValid = Number.isInteger(qty) && qty >= 1 && qty <= 10000;
  const nearestId = sorted[0]?.km != null ? String(sorted[0].id) : null;

  async function submit(e) {
    e.preventDefault();
    if (!qtyValid || !form.collectionPointId) return;
    setBusy(true);
    setResult(null);
    try {
      await api.createDonation({
        collectionPointId: form.collectionPointId,
        itemType: form.itemType,
        quantity: qty,
        pickupNote: form.pickupNote.trim(),
      });
      const hub = sorted.find((p) => String(p.id) === form.collectionPointId);
      setResult({
        kind: 'ok',
        text: `${qty} \u00d7 ${itemLabel(form.itemType)} logged for ${hub?.name ?? 'the hub'}. The inventory manager will confirm once it arrives.`,
      });
      setForm((f) => ({ ...INITIAL, collectionPointId: f.collectionPointId }));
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

      <div className="donate-grid">
        <form className="panel" onSubmit={submit} noValidate>
          <div className="panel-body form">
            {result && (
              <Banner kind={result.kind} onClose={() => setResult(null)}>
                {result.text}
              </Banner>
            )}

            <div className="field">
              <label className="label" htmlFor="cp">
                Collection point
                {nearestId && form.collectionPointId === nearestId && <span className="tag">Nearest</span>}
              </label>
              <select id="cp" className="select" value={form.collectionPointId} onChange={set('collectionPointId')} required>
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

            <div className="form-actions">
              <button type="submit" className="btn btn--primary" disabled={busy || !qtyValid || !form.collectionPointId}>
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
    </>
  );
}

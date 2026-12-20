import { useState } from 'react';
import { api } from './api';
import { Banner, Empty, ITEM_TYPES, PageHead, SkeletonRows, StatusPill, Urgency, fmt, itemLabel, useLoad } from './ui.jsx';

export default function ShelterPortalPage({ user }) {
  const { data: shelters, error, reload } = useLoad(() => api.getShelters(), []);
  const shelter = (shelters ?? []).find((s) => !user?.shelterId || s.id === user.shelterId) ?? shelters?.[0] ?? null;

  const { data: needs, error: needsError, reload: reloadNeeds } = useLoad(
    () => (shelter ? api.getShelterNeeds(shelter.id) : Promise.resolve([])),
    [shelter?.id],
  );

  const [itemType, setItemType] = useState('BLANKET');
  const [needed, setNeeded] = useState(20);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState(null);

  async function submit(e) {
    e.preventDefault();
    if (!shelter || busy) return;
    const qty = Number(needed);
    if (!Number.isInteger(qty) || qty < 0 || qty > 10000) {
      setNotice({ kind: 'err', text: 'Enter a whole number from 0 to 10,000.' });
      return;
    }
    setBusy(true);
    setNotice(null);
    try {
      await api.saveShelterNeed(shelter.id, { itemType, needed: qty });
      setNotice({ kind: 'ok', text: `Saved ${fmt(qty)} \u00d7 ${itemLabel(itemType)} requirement for ${shelter.name}.` });
      reloadNeeds();
      reload();
    } catch (err) {
      setNotice({ kind: 'err', text: err?.message || 'Could not update shelter requirement.' });
    } finally {
      setBusy(false);
    }
  }

  return (
    <>
      <PageHead
        eyebrow="Shelter portal"
        title={shelter?.name ?? 'Your shelter'}
        lede={shelter?.address ?? 'Manage your winter clothing requirements and track incoming deliveries.'}
      >
        {shelter && <Urgency level={shelter.urgency} />}
      </PageHead>

      {(error || needsError || notice) && (
        <div style={{ marginBottom: 20 }}>
          <Banner kind={notice?.kind ?? 'err'} onClose={notice ? () => setNotice(null) : undefined}>
            {notice?.text ?? error ?? needsError}
          </Banner>
        </div>
      )}

      <div className="donate-grid">
        <form className="panel" onSubmit={submit} noValidate>
          <div className="panel-head">
            <h2 className="panel-title">Create or update requirement</h2>
          </div>
          <div className="panel-body form">
            <div className="field">
              <label className="label" htmlFor="sh-item">Item type</label>
              <select id="sh-item" className="select" value={itemType} onChange={(e) => setItemType(e.target.value)}>
                {ITEM_TYPES.map((t) => (
                  <option key={t} value={t}>{itemLabel(t)}</option>
                ))}
              </select>
            </div>
            <div className="field">
              <label className="label" htmlFor="sh-qty">
                Total needed <span className="hint">0 &ndash; 10,000 (0 closes)</span>
              </label>
              <input
                id="sh-qty"
                className="input num"
                type="number"
                min={0}
                max={10000}
                value={needed}
                onChange={(e) => setNeeded(e.target.value)}
              />
            </div>
            <div className="form-actions">
              <button type="submit" className="btn btn--primary" disabled={busy || !shelter}>
                {busy ? 'Saving\u2026' : 'Save requirement'}
              </button>
            </div>
          </div>
        </form>

        <section className="panel" aria-label="Shelter requirements">
          <div className="panel-head">
            <h2 className="panel-title">Current &amp; fulfilled needs</h2>
            <span className="panel-meta num">{needs ? `${needs.length} item${needs.length === 1 ? '' : 's'}` : ''}</span>
          </div>
          {!needs ? (
            <SkeletonRows count={3} />
          ) : needs.length === 0 ? (
            <Empty title="No requirements yet">Use the form to request blankets or warm clothing for your shelter.</Empty>
          ) : (
            <ul className="needs">
              {needs.map((n) => {
                const totalNeeded = Number(n.needed || 0);
                const fulfilled = Number(n.fulfilled || 0);
                const pct = totalNeeded > 0 ? Math.min(100, Math.round((fulfilled / totalNeeded) * 100)) : 0;
                return (
                  <li key={n.id ?? n.itemType} className="need">
                    <div className="need-top">
                      <span className="strong">{itemLabel(n.itemType)}</span>
                      <StatusPill status={n.status} />
                    </div>
                    <div className="need-nums num">
                      <span>{fmt(fulfilled)} delivered</span>
                      <span className="muted">{fmt(n.remainingNeed)} remaining of {fmt(totalNeeded)}</span>
                    </div>
                    <div className="progress" role="progressbar" aria-valuenow={pct} aria-valuemin={0} aria-valuemax={100}>
                      <i style={{ width: `${pct}%` }} />
                    </div>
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

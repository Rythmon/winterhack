import { useState } from 'react';
import { api } from './api';
import { Banner, Empty, Icon, PageHead, SkeletonRows, fmt, itemLabel, useLoad } from './ui.jsx';

const stockBreakdown = (summary = {}) => Object.entries(summary)
  .filter(([, quantity]) => Number(quantity) > 0)
  .map(([type, quantity]) => `${itemLabel(type)}: ${fmt(quantity)}`)
  .join(' · ');

export default function CollectionPointsPage() {
  const { data: hubs, error } = useLoad(() => api.getCollectionPoints(), []);
  const [selId, setSelId] = useState(null);
  const [view, setView] = useState('list'); // mobile: list | detail
  const sel = (hubs ?? []).find((h) => String(h.id) === String(selId)) ?? null;
  const { data: stock } = useLoad(() => (sel ? api.getStock(sel.id) : []), [sel?.id]);

  const open = (h) => {
    setSelId(h.id);
    setView('detail');
  };

  return (
    <>
      <PageHead eyebrow="Hubs" title="Collection points" lede="Stock held at each hub, and how much of it is already reserved for approved runs." />
      {error && <div style={{ marginBottom: 20 }}><Banner kind="err">{error}</Banner></div>}

      <div className="master" data-view={view}>
        <section className="panel master-list" aria-label="Hubs">
          {!hubs ? <SkeletonRows /> : hubs.length === 0 ? <Empty title="No collection points" /> : (
            <ul className="rows rows--select">
              {hubs.map((h) => (
                <li key={h.id}>
                  <button type="button" className="select-row" aria-current={String(h.id) === String(selId)} onClick={() => open(h)}>
                    <span className="row-main"><span className="row-title">{h.name}</span><span className="row-sub">{h.address}</span><span className="row-sub">{stockBreakdown(h.stockSummary) || 'No confirmed stock'}</span></span>
                    <span className="row-end"><span className="num strong">{fmt(h.totalStock)}</span><span className="row-unit">in stock</span></span>
                  </button>
                </li>
              ))}
            </ul>
          )}
        </section>

        <section className="panel master-detail" aria-label="Hub stock">
          <button type="button" className="btn btn--ghost btn--sm back-btn" onClick={() => setView('list')}><Icon name="back" size={15} /> All hubs</button>
          {!sel ? <Empty title="Select a hub">Choose a collection point to see its stock.</Empty> : (
            <>
              <div className="panel-head"><div><h2 className="panel-title">{sel.name}</h2><div className="row-sub">{sel.address}</div></div></div>
              {!stock ? <SkeletonRows count={3} /> : stock.length === 0 ? <Empty title="No stock yet">Confirmed donations will appear here.</Empty> : (
                <ul className="rows">
                  <li className="row row--head"><span className="row-main">Item</span><span className="cell-num">Available</span><span className="cell-num">Reserved</span></li>
                  {stock.map((r) => (
                    <li key={r.itemType} className="row">
                      <span className="row-main row-title">{itemLabel(r.itemType)}</span>
                      <span className="cell-num num">{fmt(r.available)}</span>
                      <span className="cell-num num muted">{fmt(r.reserved)}</span>
                    </li>
                  ))}
                </ul>
              )}
            </>
          )}
        </section>
      </div>
    </>
  );
}

/* eslint-disable react-refresh/only-export-components */
import { useEffect, useState } from 'react';
import { normalizeRole } from './roles.js';

/* ---------- constants ---------- */
export const ROLES = [
  { value: 'DONOR', label: 'Donor' },
  { value: 'VOLUNTEER', label: 'Volunteer' },
  { value: 'SHELTER', label: 'Shelter' },
  { value: 'INVENTORY_MANAGER', label: 'Inventory manager' },
];
export const roleLabel = (role) => ROLES.find((r) => r.value === normalizeRole(role))?.label ?? 'Donor';

export const ITEM_TYPES = ['BLANKET', 'JACKET_ADULT', 'SWEATER_KID', 'SHAWL'];
const ITEM_LABELS = { BLANKET: 'Blanket', JACKET_ADULT: 'Adult jacket', SWEATER_KID: 'Kids sweater', SHAWL: 'Shawl' };
export const itemLabel = (t) =>
  ITEM_LABELS[t] ?? String(t ?? '').toLowerCase().replace(/_/g, ' ').replace(/^./, (c) => c.toUpperCase());

/* ---------- formatting ---------- */
export const fmt = (n) => Number(n ?? 0).toLocaleString('en-IN');
export function timeAgo(iso) {
  const s = Math.max(0, (Date.now() - new Date(iso).getTime()) / 1000);
  if (!Number.isFinite(s)) return '';
  if (s < 60) return 'just now';
  if (s < 3600) return `${Math.floor(s / 60)} min ago`;
  if (s < 86400) return `${Math.floor(s / 3600)} h ago`;
  return `${Math.floor(s / 86400)} d ago`;
}

/* ---------- data loading ---------- */
export function useLoad(fn, deps = [], fallback = []) {
  const [state, setState] = useState({ data: null, error: '' });
  const [tick, setTick] = useState(0);
  useEffect(() => {
    let live = true;
    Promise.resolve()
      .then(fn)
      .then((data) => live && setState({ data, error: '' }))
      .catch((e) => live && setState({ data: fallback, error: e?.message || 'Something went wrong. Try again.' }));
    return () => {
      live = false;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [...deps, tick]);
  return {
    data: state.data,
    error: state.error,
    reload: () => setTick((t) => t + 1),
    setData: (d) => setState((s) => ({ ...s, data: typeof d === 'function' ? d(s.data) : d })),
  };
}

/* ---------- icons (inline SVG, stroke) ---------- */
const PATHS = {
  home: 'M3 11l9-7 9 7M5 10v10h14V10M10 20v-6h4v6',
  plus: 'M12 5v14M5 12h14',
  list: 'M8 6h13M8 12h13M8 18h13M3 6h.01M3 12h.01M3 18h.01',
  pin: 'M12 21s7-6.2 7-11a7 7 0 10-14 0c0 4.8 7 11 7 11zM12 12a2.5 2.5 0 100-5 2.5 2.5 0 000 5z',
  route: 'M6 19a2 2 0 100-4 2 2 0 000 4zM18 9a2 2 0 100-4 2 2 0 000 4zM8 17h5a4 4 0 004-4v-2',
  inbox: 'M3 13l3-8h12l3 8M3 13v6h18v-6M3 13h5l1 2h6l1-2h5',
  truck: 'M2 6h11v10H2zM13 9h5l3 3v4h-8M7 19a2 2 0 100-4 2 2 0 000 4zM17 19a2 2 0 100-4 2 2 0 000 4z',
  warehouse: 'M3 9l9-5 9 5v11H3zM8 20v-7h8v7M8 16h8',
  building: 'M5 21V4h9v17M14 9h5v12M3 21h18M8 8h3M8 12h3M8 16h3',
  user: 'M12 12a4 4 0 100-8 4 4 0 000 8zM4 21a8 8 0 0116 0',
  menu: 'M4 7h16M4 12h16M4 17h16',
  close: 'M6 6l12 12M18 6L6 18',
  logout: 'M9 4H5v16h4M16 8l4 4-4 4M20 12H9',
  arrow: 'M5 12h14M13 6l6 6-6 6',
  check: 'M5 12.5l4.5 4.5L19 7',
  back: 'M19 12H5M11 6l-6 6 6 6',
  locate: 'M12 3v3M12 18v3M3 12h3M18 12h3M12 16a4 4 0 100-8 4 4 0 000 8z',
  alert: 'M12 8v5M12 17h.01M10.3 4.2L2.8 17.5A2 2 0 004.5 20.5h15a2 2 0 001.7-3L13.7 4.2a2 2 0 00-3.4 0z',
};
export function Icon({ name, size = 18 }) {
  return (
    <svg className="icon" width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor"
      strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" focusable="false">
      <path d={PATHS[name] ?? PATHS.alert} />
    </svg>
  );
}

export function BrandMark({ size = 28 }) {
  return (
    <svg width={size} height={size} viewBox="0 0 28 28" aria-hidden="true" focusable="false" className="brandmark">
      <rect width="28" height="28" rx="6" fill="currentColor" />
      <path d="M6 10h16M6 14h16M6 18h10" stroke="#f6f3ec" strokeWidth="1.6" strokeLinecap="round" />
      <path d="M6 18h10" stroke="#e08a5f" strokeWidth="1.6" strokeLinecap="round" />
    </svg>
  );
}

/* ---------- small building blocks ---------- */
export function PageHead({ eyebrow, title, lede, children }) {
  return (
    <header className="page-head">
      <div className="page-head-text">
        {eyebrow && <div className="eyebrow">{eyebrow}</div>}
        <h1 className="page-title">{title}</h1>
        {lede && <p className="page-lede">{lede}</p>}
      </div>
      {children && <div className="page-head-actions">{children}</div>}
    </header>
  );
}

export function Banner({ kind = 'ok', onClose, children }) {
  return (
    <div className={`banner banner--${kind === 'err' ? 'err' : 'ok'}`} role={kind === 'err' ? 'alert' : 'status'}>
      <Icon name={kind === 'err' ? 'alert' : 'check'} size={16} />
      <div className="banner-text">{children}</div>
      {onClose && (
        <button type="button" className="icon-btn icon-btn--sm" onClick={onClose} aria-label="Dismiss">
          <Icon name="close" size={14} />
        </button>
      )}
    </div>
  );
}

export const Pill = ({ tone = 'neutral', children }) => <span className={`pill pill--${tone}`}>{children}</span>;

const STATUS = {
  SUBMITTED: ['Submitted', 'neutral'],
  RECEIVED: ['Received at hub', 'info'],
  CONFIRMED: ['Received at hub', 'info'],
  MATCHED: ['Matched', 'info'],
  IN_TRANSIT: ['In transit', 'warn'],
  DELIVERED: ['Delivered', 'ok'],
  PENDING: ['Awaiting approval', 'warn'],
  REQUESTED: ['Awaiting approval', 'warn'],
  APPROVED: ['Approved', 'info'],
  DECLINED: ['Declined', 'crit'],
  OPEN: ['Open', 'warn'],
  PARTIAL: ['Partly filled', 'info'],
  PARTIALLY_FULFILLED: ['Partly filled', 'info'],
  FULFILLED: ['Fulfilled', 'ok'],
  UP: ['Operational', 'ok'],
};
export function StatusPill({ status }) {
  const key = String(status ?? '').toUpperCase().replace(/[\s-]+/g, '_');
  const [label, tone] = STATUS[key] ?? [itemLabel(status || 'Unknown'), 'neutral'];
  return <Pill tone={tone}>{label}</Pill>;
}

const URG = ['Low', 'Moderate', 'Elevated', 'High', 'Critical'];
export function Urgency({ level = 1 }) {
  const n = Math.min(5, Math.max(1, Number(level) || 1));
  return (
    <span className={`urgency urgency--${n}`} title={`Urgency ${n} of 5`}>
      <span className="urgency-ticks" aria-hidden="true">
        {[1, 2, 3, 4, 5].map((i) => <i key={i} className={i <= n ? 'on' : ''} />)}
      </span>
      <span className="urgency-label">{URG[n - 1]}</span>
      <span className="sr-only"> urgency {n} of 5</span>
    </span>
  );
}

export function Empty({ title, children }) {
  return (
    <div className="empty">
      <div className="empty-title">{title}</div>
      {children && <p className="empty-text">{children}</p>}
    </div>
  );
}

export function SkeletonRows({ count = 4 }) {
  return (
    <ul className="rows" aria-busy="true" aria-label="Loading">
      {Array.from({ length: count }, (_, i) => (
        <li key={i} className="row"><div className="skel" style={{ width: `${60 - i * 7}%` }} /></li>
      ))}
    </ul>
  );
}

export function RouteStops({ from, to }) {
  return (
    <div className="route">
      <div className="route-rail"><i /><b /><i className="end" /></div>
      <div className="route-stops">
        <div><div className="route-stop-name">{from?.name}</div><div className="route-stop-addr">{from?.address}</div></div>
        <div><div className="route-stop-name">{to?.name}</div><div className="route-stop-addr">{to?.address}</div></div>
      </div>
    </div>
  );
}

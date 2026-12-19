import { useEffect, useState } from 'react';
import { NavLink, Outlet, useLocation, useNavigate } from 'react-router-dom';
import { BrandMark, Icon, ROLES, roleLabel } from './ui.jsx';
import { ROLE_HOME, navFor, normalizeRole } from './roles.js';
import './theme.css';

const initials = (name = '') =>
  name.split(/\s+/).filter(Boolean).slice(0, 2).map((p) => p[0]?.toUpperCase()).join('') || '?';

// Short names for the phone bottom bar.
const shortLabel = (l) => {
  if (l === 'Donations inbox') return 'Inbox';
  if (l === 'Donation requests') return 'Raised';
  if (l === 'Raise a request') return 'Raise';
  const t = l.replace('Volunteer ', '');
  return t.charAt(0).toUpperCase() + t.slice(1);
};

function RoleSwitch({ role, onPick, options = ROLES }) {
  return (
    <div className="seg" role="group" aria-label="Demo role">
      {options.map((r) => (
        <button key={r.value} type="button" aria-pressed={normalizeRole(role) === r.value} onClick={() => onPick(r.value)}>
          {r.label}
        </button>
      ))}
    </div>
  );
}

/**
 * Props (match your existing auth context):
 *   user         { name, role }   role: DONOR | VOLUNTEER | INVENTORY_MANAGER
 *   onRoleChange (role) => void   Demo Mode switcher; we also navigate to that role's home
 *   onLogout     () => void
 *   badges       optional { '/inbox': 3, '/requests': 2 } counts shown on nav items
 * Routes render through <Outlet />.
 */
export default function AppLayout({ user, onRoleChange, onLogout, badges = {}, roleOptions, demoMode = false }) {
  const [drawer, setDrawer] = useState(false);
  const { pathname } = useLocation();
  const navigate = useNavigate();
  const role = normalizeRole(user?.role);
  const switchRoles = roleOptions ? ROLES.filter((r) => roleOptions.includes(r.value)) : ROLES;

  const items = navFor(role);
  const main = items.filter((n) => !n.account);
  const account = items.filter((n) => n.account);
  const mobilePrimary = main.slice(0, 4);
  const current = items.find((n) => (n.end ? pathname === n.to : pathname.startsWith(n.to)));

  const pickRole = (r) => {
    onRoleChange?.(r);
    navigate(ROLE_HOME[r] ?? '/');
  };

  useEffect(() => {
    const t = setTimeout(() => setDrawer(false), 0);
    return () => clearTimeout(t);
  }, [pathname]);
  useEffect(() => {
    if (!drawer) return undefined;
    const onKey = (e) => e.key === 'Escape' && setDrawer(false);
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [drawer]);

  const links = (list) =>
    list.map((n) => (
      <NavLink key={n.to} to={n.to} end={n.end} className={({ isActive }) => `nav-link${isActive ? ' active' : ''}`}>
        <Icon name={n.icon} />
        {n.label}
        {badges[n.to] > 0 && <span className="nav-badge num">{badges[n.to]}</span>}
      </NavLink>
    ));

  return (
    <div className="shell">
      <aside className="sidebar" aria-label="Primary">
        <div className="brand">
          <BrandMark size={28} />
          <span className="brand-name">
            Blanket Run
            <span className="brand-sub">Winter relief logistics</span>
          </span>
        </div>
        <nav className="nav">
          <span className="nav-label">{roleLabel(role)}</span>
          {links(main)}
          <span className="nav-label">Account</span>
          {links(account)}
        </nav>
        <div className="sidebar-foot">Season 2026&ndash;27{demoMode ? ' · Demo Mode' : ''}</div>
      </aside>

      <div className="main">
        <header className="topbar">
          <div className="topbar-left">
            <span className="topbar-brand">
              <BrandMark size={22} /> Blanket Run
            </span>
            <span className="crumb">
              Blanket Run / <strong>{current?.label ?? 'Home'}</strong>
            </span>
          </div>

          <div className="topbar-right">
            {onRoleChange && <div className="demo-switch">
              <span className="demo-switch-label">{demoMode ? 'Demo role' : 'Your roles'}</span>
              <RoleSwitch role={role} onPick={pickRole} options={switchRoles} />
            </div>}
            <div className="user-pill">
              <span className="avatar" aria-hidden="true">{initials(user?.name)}</span>
              <span className="user-meta">
                <span className="user-name">{user?.name}</span>
                <span className="user-role">{roleLabel(role).toLowerCase()}</span>
              </span>
            </div>
            <button type="button" className="btn btn--ghost btn--sm logout-desktop" onClick={onLogout}>
              <Icon name="logout" size={15} /> Log out
            </button>
          </div>
        </header>

        <main className="content">
          <Outlet />
        </main>
      </div>

      <nav className="bottombar" aria-label="Primary mobile">
        {mobilePrimary.map((n) => (
          <NavLink key={n.to} to={n.to} end={n.end} className={({ isActive }) => (isActive ? 'active' : '')}>
            <Icon name={n.icon} size={20} />
            {shortLabel(n.label)}
            {badges[n.to] > 0 && <span className="nav-badge num">{badges[n.to]}</span>}
          </NavLink>
        ))}
        <button type="button" onClick={() => setDrawer(true)} aria-haspopup="dialog" aria-expanded={drawer}>
          <Icon name="menu" size={20} />
          More
        </button>
      </nav>

      {drawer && (
        <>
          <div className="drawer-scrim" onClick={() => setDrawer(false)} />
          <div className="drawer" role="dialog" aria-modal="true" aria-label="Menu">
            <div className="drawer-head">
              <div className="user-pill">
                <span className="avatar" aria-hidden="true">{initials(user?.name)}</span>
                <span className="user-meta" style={{ display: 'flex' }}>
                  <span className="user-name">{user?.name}</span>
                  <span className="user-role">{roleLabel(role).toLowerCase()}</span>
                </span>
              </div>
              <button type="button" className="icon-btn" onClick={() => setDrawer(false)} aria-label="Close menu">
                <Icon name="close" />
              </button>
            </div>
            <nav className="nav">{links(items)}</nav>
            <div className="drawer-section">
              {onRoleChange && <><div className="eyebrow" style={{ marginBottom: 8 }}>{demoMode ? 'Demo role' : 'Your roles'}</div>
              <div className="seg" role="group" aria-label="Available roles" style={{ display: 'flex' }}>
                {switchRoles.map((r) => (
                  <button key={r.value} type="button" aria-pressed={role === r.value} onClick={() => pickRole(r.value)}>
                    {r.label.replace('Inventory manager', 'Manager')}
                  </button>
                ))}
              </div></>}
              <button type="button" className="btn btn--block" style={{ marginTop: 16 }} onClick={onLogout}>
                <Icon name="logout" size={16} /> Log out
              </button>
            </div>
          </div>
        </>
      )}
    </div>
  );
}

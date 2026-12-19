// Role model + role-based navigation. Roles: DONOR | VOLUNTEER | SHELTER | INVENTORY_MANAGER
export const ROLE_HOME = {
  DONOR: '/donate',
  VOLUNTEER: '/runs',
  SHELTER: '/shelter',
  INVENTORY_MANAGER: '/',
};

export function normalizeRole(role) {
  const r = String(role ?? '').toUpperCase().replace(/[\s-]+/g, '_');
  if (r === 'MANAGER' || r === 'INVENTORY' || r === 'INVENTORY_MANAGER' || r === 'COORDINATOR') return 'INVENTORY_MANAGER';
  if (r === 'VOLUNTEER') return 'VOLUNTEER';
  if (r === 'SHELTER') return 'SHELTER';
  return 'DONOR';
}

const PROFILE = { to: '/profile', label: 'Profile', icon: 'user', account: true };

const NAV = {
  DONOR: [
    { to: '/donate', label: 'Donate', icon: 'plus' },
    { to: '/my-donations', label: 'My donations', icon: 'list' },
    PROFILE,
  ],
  VOLUNTEER: [
    { to: '/runs', label: 'Nearby runs', icon: 'pin' },
    { to: '/my-runs', label: 'My runs', icon: 'route' },
    { to: '/raise', label: 'Raise a request', icon: 'plus' },
    PROFILE,
  ],
  SHELTER: [
    { to: '/shelter', label: 'My shelter', icon: 'building' },
    PROFILE,
  ],
  INVENTORY_MANAGER: [
    { to: '/', label: 'Overview', icon: 'home', end: true },
    { to: '/inbox', label: 'Donations inbox', icon: 'inbox' },
    { to: '/requests', label: 'Volunteer requests', icon: 'truck' },
    { to: '/donation-requests', label: 'Donation requests', icon: 'list' },
    { to: '/hubs', label: 'Hubs', icon: 'warehouse' },
    { to: '/shelters', label: 'Shelters', icon: 'building' },
    PROFILE,
  ],
};

export const navFor = (role) => NAV[normalizeRole(role)];

export const localTestEnabled = import.meta.env.DEV && import.meta.env.VITE_LOCAL_TEST === 'true';

const KEY = 'br.local-test-user';
const roles = {
  'donor@local': 'DONOR',
  'volunteer@local': 'VOLUNTEER',
  'manager@local': 'INVENTORY_MANAGER',
};
let localMember = null;

export function localMemberFor(email) {
  const id = String(email ?? '').trim().toLowerCase();
  const role = roles[id];
  return role ? { id, name: id.split('@')[0], email: id, role, groups: [role] } : null;
}

export function getLocalMember() {
  if (!localTestEnabled) return null;
  if (localMember) return localMember;
  try { localMember = localMemberFor(sessionStorage.getItem(KEY)); }
  catch { localMember = null; }
  return localMember;
}

export function setLocalMember(member) {
  localMember = member;
  if (!localTestEnabled) return;
  try {
    if (member) sessionStorage.setItem(KEY, member.id);
    else sessionStorage.removeItem(KEY);
  } catch { /* Storage may be disabled in private browsing. */ }
}

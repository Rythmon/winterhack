import { fetchAuthSession } from 'aws-amplify/auth';

const API_BASE_URL = (import.meta.env.VITE_API_BASE_URL || '').replace(/\/$/, '');

async function request(path, options = {}) {
  let authorization = '';
  const isDemo = localStorage.getItem('blanket-run-demo') === 'true';

  if (!isDemo) {
    try {
      const session = await fetchAuthSession();
      const idToken = session.tokens?.idToken?.toString();
      if (idToken) authorization = `Bearer ${idToken}`;
    } catch {
      // Backend will reject protected requests if no valid session exists.
    }
  }

  const response = await fetch(`${API_BASE_URL}${path}`, {
    ...options,
    headers: {
      'Content-Type': 'application/json',
      ...(authorization ? { Authorization: authorization } : {}),
      ...(options.headers || {}),
    },
  });

  if (!response.ok) {
    let message = `Request failed (${response.status})`;
    try {
      const body = await response.json();
      message = body.message || body.error || message;
    } catch {
      // Keep status fallback.
    }
    throw new Error(message);
  }

  if (response.status === 204) return null;
  return response.json();
}

const mapHub = (cp) => ({
  id: cp.cpId,
  name: cp.name,
  address: cp.address || 'Hub location',
  latitude: cp.lat,
  longitude: cp.lng,
  totalStock: Object.values(cp.stockSummary || {}).reduce((acc, v) => acc + Number(v || 0), 0),
  stockSummary: cp.stockSummary || {},
});

const mapShelter = (s) => ({
  id: s.shelterId,
  name: s.name,
  address: s.address || 'Address pending',
  latitude: s.lat,
  longitude: s.lng,
  urgency: s.urgency ?? 1,
  requests: s.requests || [],
});

function haversineKm(a, b) {
  if (a?.latitude == null || a?.longitude == null || b?.latitude == null || b?.longitude == null) return 0;
  const r = 6371;
  const dLat = ((Number(b.latitude) - Number(a.latitude)) * Math.PI) / 180;
  const dLng = ((Number(b.longitude) - Number(a.longitude)) * Math.PI) / 180;
  const x =
    Math.sin(dLat / 2) ** 2 +
    Math.cos((Number(a.latitude) * Math.PI) / 180) *
      Math.cos((Number(b.latitude) * Math.PI) / 180) *
      Math.sin(dLng / 2) ** 2;
  return Math.round(r * 2 * Math.atan2(Math.sqrt(x), Math.sqrt(1 - x)) * 10) / 10;
}

// Local workflow queues for actions not yet exposed by the deployed main backend
const readStore = (key, fallback = []) => {
  try {
    return JSON.parse(localStorage.getItem(key) || 'null') ?? fallback;
  } catch {
    return fallback;
  }
};
const writeStore = (key, value) => localStorage.setItem(key, JSON.stringify(value));

export const api = {
  // Shared
  getCollectionPoints: async () => (await request('/collection-points')).map(mapHub),
  getShelters: async () => (await request('/shelters')).map(mapShelter),

  // Inventory Manager
  getSummary: () => request('/dashboard'),
  getOpenNeeds: async () => (await request('/shelters')).map(mapShelter),
  getHealth: () => request('/health'),
  getStock: (cpId) => request(`/collection-points/${encodeURIComponent(cpId)}/stock`),
  getShelterNeeds: async (shelterId) => {
    const detail = await request(`/shelters/${encodeURIComponent(shelterId)}`);
    return (detail.requests || []).map((r) => ({
      id: r.itemType,
      itemType: r.itemType,
      needed: r.needed,
      fulfilled: r.fulfilled,
      remainingNeed: r.remainingNeed,
      status: r.status,
      version: r.version,
    }));
  },
  saveShelterNeed: async (shelterId, { itemType, needed }) => {
    const detail = await request(`/shelters/${encodeURIComponent(shelterId)}`);
    const existing = (detail.requests || []).find((r) => r.itemType === itemType);
    return request(`/shelters/${encodeURIComponent(shelterId)}/requests`, {
      method: 'PUT',
      body: JSON.stringify({
        itemType,
        needed: Number(needed),
        ...(existing ? { expectedVersion: existing.version } : {}),
      }),
    });
  },

  // Donor
  createDonation: async ({ collectionPointId, itemType, quantity, pickupNote, requestId }) => {
    const qty = Number(quantity);
    const res = await request(`/collection-points/${encodeURIComponent(collectionPointId)}/donations`, {
      method: 'POST',
      headers: {
        'Idempotency-Key': crypto.randomUUID(),
      },
      body: JSON.stringify({
        itemType,
        qty,
        note: pickupNote || '',
        ...(requestId ? { requestId } : {}),
      }),
    });
    const points = await api.getCollectionPoints().catch(() => []);
    const cp = points.find((p) => String(p.id) === String(collectionPointId)) || { id: collectionPointId, name: collectionPointId };
    const entry = {
      id: `don-${Date.now()}`,
      itemType,
      quantity: qty,
      pickupNote: pickupNote || '',
      requestId: requestId || undefined,
      status: 'RECEIVED',
      createdAt: new Date().toISOString(),
      collectionPoint: cp,
      donor: { name: 'Current Donor' },
    };
    writeStore('br-my-donations', [entry, ...readStore('br-my-donations')]);
    if (requestId) {
      const updated = readStore('br-donation-requests').map((r) => {
        if (r.id !== requestId) return r;
        const donated = Number(r.donated || 0) + qty;
        return {
          ...r,
          donated,
          status: donated >= Number(r.quantity) ? 'FULFILLED' : r.status,
        };
      });
      writeStore('br-donation-requests', updated);
    }
    return res;
  },
  getMyDonations: async () => readStore('br-my-donations'),

  // Volunteer-raised donation requests
  createDonationRequest: async ({ locality, itemType, quantity, note, latitude, longitude }) => {
    const qty = Number(quantity);
    if (!locality || !String(locality).trim()) throw new Error('Locality is required.');
    if (!Number.isInteger(qty) || qty < 1 || qty > 10000) throw new Error('Quantity must be between 1 and 10,000.');
    if (note && String(note).length > 200) throw new Error('Note must be 200 characters or fewer.');
    const entry = {
      id: `vdr-${Date.now()}`,
      itemType,
      quantity: qty,
      donated: 0,
      status: 'PENDING',
      locality: String(locality).trim(),
      note: note ? String(note).trim() : '',
      createdAt: new Date().toISOString(),
      volunteer: { name: 'Demo Volunteer' },
      latitude: latitude ?? null,
      longitude: longitude ?? null,
    };
    writeStore('br-donation-requests', [entry, ...readStore('br-donation-requests')]);
    return entry;
  },
  getMyDonationRequests: async () => readStore('br-donation-requests'),
  getNearbyDonationRequests: async ({ lat, lng, radiusKm } = {}) => {
    const approved = readStore('br-donation-requests').filter((r) => r.status === 'APPROVED');
    return approved
      .map((r) => {
        const distanceKm =
          lat != null && lng != null && r.latitude != null && r.longitude != null
            ? haversineKm({ latitude: lat, longitude: lng }, { latitude: r.latitude, longitude: r.longitude })
            : null;
        return { ...r, distanceKm };
      })
      .filter((r) => radiusKm == null || r.distanceKm == null || r.distanceKm <= radiusKm)
      .sort((a, b) => (a.distanceKm ?? 1e9) - (b.distanceKm ?? 1e9));
  },
  getDonationRequestsInbox: async () => readStore('br-donation-requests').filter((r) => r.status === 'PENDING'),
  decideDonationRequest: async (id, decision) => {
    const nextStatus = decision === 'APPROVE' ? 'APPROVED' : 'DECLINED';
    writeStore(
      'br-donation-requests',
      readStore('br-donation-requests').map((r) => (r.id === id ? { ...r, status: nextStatus } : r)),
    );
    return { ok: true, status: nextStatus };
  },

  // Volunteer
  getMatches: async ({ lat, lng, radiusKm } = {}) => {
    const [cps, shelters] = await Promise.all([api.getCollectionPoints(), api.getShelters()]);
    const list = [];
    for (const s of shelters) {
      for (const req of s.requests || []) {
        if (!req.remainingNeed || req.remainingNeed <= 0) continue;
        for (const cp of cps) {
          const available = cp.stockSummary?.[req.itemType] || 0;
          if (available <= 0) continue;
          if (lat != null && lng != null && radiusKm != null && cp.latitude != null && cp.longitude != null) {
            const distFromUser = haversineKm({ latitude: lat, longitude: lng }, cp);
            if (distFromUser > radiusKm) continue;
          }
          list.push({
            id: `${cp.id}:${s.id}:${req.itemType}`,
            itemType: req.itemType,
            distanceKm: haversineKm(cp, s),
            urgency: s.urgency ?? 1,
            matchableQty: Math.min(available, req.remainingNeed),
            collectionPoint: cp,
            shelter: s,
          });
        }
      }
    }
    return list.sort((a, b) => b.urgency - a.urgency || a.distanceKm - b.distanceKm);
  },
  requestRun: async (match) => {
    const run = {
      id: `run-${Date.now()}`,
      itemType: match.itemType,
      quantity: match.matchableQty,
      urgency: match.urgency,
      status: 'PENDING',
      distanceKm: match.distanceKm,
      createdAt: new Date().toISOString(),
      volunteer: { name: 'Demo Volunteer' },
      collectionPoint: match.collectionPoint,
      shelter: match.shelter,
    };
    writeStore('br-my-runs', [run, ...readStore('br-my-runs')]);
    writeStore('br-run-requests', [run, ...readStore('br-run-requests')]);
    return run;
  },
  getMyRuns: async () => readStore('br-my-runs'),
  updateRun: async (id, status) => {
    const update = (arr) => arr.map((r) => (r.id === id ? { ...r, status } : r));
    writeStore('br-my-runs', update(readStore('br-my-runs')));
    writeStore('br-run-requests', update(readStore('br-run-requests')));
    return { ok: true };
  },

  // Manager inbox & run approvals
  getDonationsInbox: async () => readStore('br-donations-inbox'),
  confirmDonation: async (id) => {
    writeStore('br-donations-inbox', readStore('br-donations-inbox').filter((d) => d.id !== id));
    return { ok: true };
  },
  getRunRequests: async () => readStore('br-run-requests').filter((r) => r.status === 'PENDING'),
  decideRunRequest: async (id, decision) => {
    const nextStatus = decision === 'APPROVE' ? 'APPROVED' : 'DECLINED';
    writeStore('br-run-requests', readStore('br-run-requests').filter((r) => r.id !== id));
    writeStore('br-my-runs', readStore('br-my-runs').map((r) => (r.id === id ? { ...r, status: nextStatus } : r)));
    return { ok: true };
  },
};

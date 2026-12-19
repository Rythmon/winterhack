import { fetchAuthSession, getCurrentUser } from 'aws-amplify/auth';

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

const mapDonation = (d, points = []) => {
  const point = points.find((p) => String(p.id) === String(d.cpId));
  return {
    id: d.donationId,
    itemType: d.itemType,
    quantity: Number(d.qty || 0),
    pickupNote: d.note || '',
    status: d.status,
    createdAt: d.createdAt,
    latitude: d.latitude ?? null,
    longitude: d.longitude ?? null,
    collectionPoint: point || { id: d.cpId, name: d.cpId || 'Collection point' },
    donor: { name: d.donorId || 'Donor' },
  };
};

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
const seedOnce = (key, fallback) => {
  if (localStorage.getItem(key) === null) writeStore(key, fallback);
  return readStore(key, fallback);
};
const isDemo = () => localStorage.getItem('blanket-run-demo') === 'true';

async function actorId() {
  if (isDemo()) return 'demo-volunteer';
  try {
    const user = await getCurrentUser();
    return user.username;
  } catch {
    throw new Error('Sign in before claiming or updating a run.');
  }
}

const uuid = () => globalThis.crypto?.randomUUID?.() || `${Date.now()}-${Math.random().toString(16).slice(2)}`;

const claimStatus = (status) => {
  const value = String(status || '').toUpperCase();
  if (value === 'CLAIMED' || value === 'HOLD') return 'APPROVED';
  if (value === 'PICKED_UP') return 'IN_TRANSIT';
  if (value === 'DELIVERED') return 'DELIVERED';
  if (value === 'CANCELLED' || value === 'EXPIRED') return 'DECLINED';
  return value;
};

const INITIAL_RUN_REQUESTS = [
  {
    id: 'run-demo-1',
    itemType: 'BLANKET',
    quantity: 20,
    urgency: 5,
    status: 'PENDING',
    distanceKm: 1.2,
    createdAt: new Date(Date.now() - 18 * 60 * 1000).toISOString(),
    volunteer: { name: 'Aarav Sharma' },
    collectionPoint: { id: 'cp-1', name: 'Civil Lines Community Hub', address: '14 MG Marg, Civil Lines, Prayagraj', latitude: 25.4530, longitude: 81.8330 },
    shelter: { id: 'sh-1', name: 'Junction Night Shelter', address: 'Near Prayagraj Junction Platform 1', latitude: 25.4448, longitude: 81.8256 },
  },
  {
    id: 'run-demo-2',
    itemType: 'JACKET_ADULT',
    quantity: 12,
    urgency: 4,
    status: 'PENDING',
    distanceKm: 4.8,
    createdAt: new Date(Date.now() - 42 * 60 * 1000).toISOString(),
    volunteer: { name: 'Priya Verma' },
    collectionPoint: { id: 'cp-2', name: 'Teliyarganj Campus Drop-off', address: 'MNNIT Gate 1, Teliyarganj, Prayagraj', latitude: 25.4920, longitude: 81.8639 },
    shelter: { id: 'sh-2', name: 'Sangam Ghat Relief Camp', address: 'Parade Ground, Daraganj, Prayagraj', latitude: 25.4310, longitude: 81.8840 },
  },
];

const INITIAL_DONATIONS_INBOX = [
  {
    id: 'don-inbox-1',
    itemType: 'BLANKET',
    quantity: 15,
    pickupNote: 'Dropped at front desk by hostel volunteers',
    status: 'SUBMITTED',
    createdAt: new Date(Date.now() - 25 * 60 * 1000).toISOString(),
    donor: { name: 'Rohan Gupta' },
    collectionPoint: { id: 'cp-1', name: 'Civil Lines Community Hub' },
  },
  {
    id: 'don-inbox-2',
    itemType: 'SWEATER_KID',
    quantity: 10,
    pickupNote: 'Two sealed bags',
    status: 'SUBMITTED',
    createdAt: new Date(Date.now() - 55 * 60 * 1000).toISOString(),
    donor: { name: 'Meera Nair' },
    collectionPoint: { id: 'cp-3', name: 'Katra Winter Relief Desk' },
  },
];

const INITIAL_DONATION_REQUESTS = [
  {
    id: 'vdr-demo-1',
    itemType: 'BLANKET',
    quantity: 30,
    donated: 10,
    status: 'APPROVED',
    locality: 'Civil Lines Community Hub',
    note: 'Night outreach around Subhash Chowk',
    createdAt: new Date(Date.now() - 90 * 60 * 1000).toISOString(),
    volunteer: { name: 'Aarav Sharma' },
    latitude: 25.4530,
    longitude: 81.8330,
  },
  {
    id: 'vdr-demo-2',
    itemType: 'SHAWL',
    quantity: 20,
    donated: 0,
    status: 'PENDING',
    locality: 'Katra Winter Relief Desk',
    note: 'Needed for elderly residents near Katra market',
    createdAt: new Date(Date.now() - 15 * 60 * 1000).toISOString(),
    volunteer: { name: 'Priya Verma' },
    latitude: 25.4645,
    longitude: 81.8520,
  },
];

const DEMO_HUBS = [
  { id: 'cp-1', name: 'Civil Lines Community Hub', address: '14 MG Marg, Civil Lines, Prayagraj', latitude: 25.4530, longitude: 81.8330, totalStock: 65, stockSummary: { BLANKET: 45, JACKET_ADULT: 20 } },
  { id: 'cp-2', name: 'Teliyarganj Campus Drop-off', address: 'MNNIT Gate 1, Teliyarganj, Prayagraj', latitude: 25.4920, longitude: 81.8639, totalStock: 55, stockSummary: { BLANKET: 30, JACKET_ADULT: 25 } },
  { id: 'cp-3', name: 'Katra Winter Relief Desk', address: 'University Road, Katra, Prayagraj', latitude: 25.4645, longitude: 81.8520, totalStock: 15, stockSummary: { BLANKET: 15 } },
];

const DEMO_SHELTERS = [
  {
    id: 'sh-1', name: 'Junction Night Shelter', address: 'Near Prayagraj Junction Platform 1', latitude: 25.4448, longitude: 81.8256, urgency: 5,
    requests: [{ id: 'BLANKET', itemType: 'BLANKET', needed: 40, fulfilled: 0, remainingNeed: 40, status: 'OPEN', version: 1 }, { id: 'JACKET_ADULT', itemType: 'JACKET_ADULT', needed: 15, fulfilled: 0, remainingNeed: 15, status: 'OPEN', version: 1 }],
  },
  {
    id: 'sh-2', name: 'Sangam Ghat Relief Camp', address: 'Parade Ground, Daraganj, Prayagraj', latitude: 25.4310, longitude: 81.8840, urgency: 4,
    requests: [{ id: 'BLANKET', itemType: 'BLANKET', needed: 60, fulfilled: 0, remainingNeed: 60, status: 'OPEN', version: 1 }],
  },
  {
    id: 'sh-3', name: 'Naini Rain Basera', address: 'ADA Colony, Naini, Prayagraj', latitude: 25.3880, longitude: 81.8690, urgency: 3,
    requests: [{ id: 'JACKET_ADULT', itemType: 'JACKET_ADULT', needed: 20, fulfilled: 0, remainingNeed: 20, status: 'OPEN', version: 1 }],
  },
];

export const api = {
  // Shared
  getCollectionPoints: async () => {
    if (isDemo()) return DEMO_HUBS;
    try {
      return (await request('/collection-points')).map(mapHub);
    } catch (err) {
      if (err.message === 'Unauthorized') return DEMO_HUBS;
      throw err;
    }
  },
  getShelters: async () => {
    if (isDemo()) return DEMO_SHELTERS;
    try {
      return (await request('/shelters')).map(mapShelter);
    } catch (err) {
      if (err.message === 'Unauthorized') return DEMO_SHELTERS;
      throw err;
    }
  },

  // Inventory Manager
  getSummary: async () => {
    if (isDemo()) return { totalDonated: 135, totalAvailable: 135, totalInTransit: 18, totalDelivered: 42, openNeeds: 95 };
    return request('/dashboard');
  },
  getOpenNeeds: async () => {
    if (isDemo()) return DEMO_SHELTERS;
    return (await request('/shelters')).map(mapShelter);
  },
  getHealth: () => isDemo() ? Promise.resolve({ status: 'UP', profile: 'demo' }) : request('/health'),
  getStock: (cpId) => {
    if (isDemo()) {
      const hub = DEMO_HUBS.find((item) => item.id === cpId) || DEMO_HUBS[0];
      return Promise.resolve(Object.entries(hub.stockSummary).map(([itemType, available]) => ({ cpId: hub.id, itemType, available, reserved: 0, delivered: 0, totalDonated: available, version: 1 })));
    }
    return request(`/collection-points/${encodeURIComponent(cpId)}/stock`);
  },
  getShelterNeeds: async (shelterId) => {
    if (isDemo()) {
      const shelter = DEMO_SHELTERS.find((item) => item.id === shelterId);
      return shelter?.requests || [];
    }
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
    if (isDemo()) {
      const shelter = DEMO_SHELTERS.find((item) => item.id === shelterId);
      if (!shelter) throw new Error('Shelter not found');
      const existing = shelter.requests.find((request) => request.itemType === itemType);
      if (existing) {
        existing.needed = Number(needed);
        existing.remainingNeed = Math.max(0, Number(needed) - existing.fulfilled);
        existing.version += 1;
      } else {
        shelter.requests.push({ id: itemType, itemType, needed: Number(needed), fulfilled: 0, remainingNeed: Number(needed), status: 'OPEN', version: 1 });
      }
      return shelter.requests;
    }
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
  createDonation: async ({ collectionPointId, itemType, quantity, pickupNote, requestId, latitude, longitude, photo }) => {
    const qty = Number(quantity);
    let res = { status: 'RECEIVED' };
    if (!isDemo()) {
      const donorId = await actorId();
      const donation = await request(`/collection-points/${encodeURIComponent(collectionPointId)}/donations`, {
        method: 'POST',
        headers: {
          'X-Actor-Id': donorId,
          'Idempotency-Key': uuid(),
        },
        body: JSON.stringify({ itemType, qty: Number(quantity), note: pickupNote || '', requestId: requestId || null, latitude, longitude }),
      });
      return donation;
    }
    const entry = {
      id: `don-${Date.now()}`,
      itemType,
      quantity: Number(quantity),
      pickupNote: pickupNote || '',
      ...(requestId ? { requestId } : {}),
      latitude: latitude ?? null,
      longitude: longitude ?? null,
      photo: photo || '',
      status: 'SUBMITTED',
      createdAt: new Date().toISOString(),
      collectionPoint: DEMO_HUBS.find((p) => String(p.id) === String(collectionPointId)) || { id: collectionPointId, name: collectionPointId },
      donor: { name: 'Current Donor' },
    };
    writeStore('br-my-donations', [entry, ...readStore('br-my-donations')]);
    return entry;
  },
  getMyDonations: async () => {
    if (isDemo()) return readStore('br-my-donations');
    const donorId = await actorId();
    const [donations, points] = await Promise.all([
      request('/donations/mine', { headers: { 'X-Actor-Id': donorId } }),
      api.getCollectionPoints(),
    ]);
    return donations.map((d) => mapDonation(d, points));
  },

  // Volunteer-raised donation requests
  createDonationRequest: async ({ locality, itemType, quantity, note, latitude, longitude }) => {
    const qty = Number(quantity);
    if (!locality || !String(locality).trim()) throw new Error('Locality is required.');
    if (!Number.isInteger(qty) || qty < 1 || qty > 10000) throw new Error('Quantity must be between 1 and 10,000.');
    if (note && String(note).length > 200) throw new Error('Note must be 200 characters or fewer.');
    if (!isDemo()) {
      const volunteerId = await actorId();
      const entry = await request('/donation-requests', {
        method: 'POST',
        headers: { 'X-Actor-Id': volunteerId },
        body: JSON.stringify({ locality: String(locality).trim(), itemType, quantity: qty, note: note || '', latitude, longitude }),
      });
      return { ...entry, volunteer: { name: entry.volunteerId || 'Volunteer' } };
    }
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
    writeStore('br-donation-requests', [entry, ...seedOnce('br-donation-requests', INITIAL_DONATION_REQUESTS)]);
    return entry;
  },
  getMyDonationRequests: async () => {
    if (isDemo()) return seedOnce('br-donation-requests', INITIAL_DONATION_REQUESTS);
    const volunteerId = await actorId();
    const requests = await request('/donation-requests/mine', { headers: { 'X-Actor-Id': volunteerId } });
    return requests.map((r) => ({ ...r, volunteer: { name: r.volunteerId || 'Volunteer' } }));
  },
  getNearbyDonationRequests: async ({ lat, lng, radiusKm } = {}) => {
    const approved = isDemo()
      ? seedOnce('br-donation-requests', INITIAL_DONATION_REQUESTS).filter((r) => r.status === 'APPROVED')
      : await request('/donation-requests?status=APPROVED');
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
  getDonationRequestsInbox: async () => {
    const requests = isDemo()
      ? seedOnce('br-donation-requests', INITIAL_DONATION_REQUESTS).filter((r) => r.status === 'PENDING')
      : await request('/donation-requests?status=PENDING');
    return requests.map((r) => ({ ...r, volunteer: r.volunteer || { name: r.volunteerId || 'Volunteer' } }));
  },
  decideDonationRequest: async (id, decision) => {
    const nextStatus = decision === 'APPROVE' ? 'APPROVED' : 'DECLINED';
    if (!isDemo()) {
      return request(`/donation-requests/${encodeURIComponent(id)}/${decision === 'APPROVE' ? 'approve' : 'decline'}`, { method: 'POST' });
    }
    writeStore(
      'br-donation-requests',
      seedOnce('br-donation-requests', INITIAL_DONATION_REQUESTS).map((r) => (r.id === id ? { ...r, status: nextStatus } : r)),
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
            shelterRequestVersion: req.version,
          });
        }
      }
    }
    const donorListings = readStore('br-my-donations', []).filter((d) => ['RECEIVED', 'SUBMITTED'].includes(String(d.status).toUpperCase()));
    donorListings.forEach((donation) => {
      let hub = cps[0];
      if (donation.latitude != null && donation.longitude != null && cps.length) {
        hub = [...cps].sort((a, b) => haversineKm({ latitude: donation.latitude, longitude: donation.longitude }, a) - haversineKm({ latitude: donation.latitude, longitude: donation.longitude }, b))[0];
      }
      if (!hub) return;
      list.push({
        id: `donor-pickup:${donation.id}`,
        kind: 'DONOR_PICKUP',
        itemType: donation.itemType,
        distanceKm: haversineKm({ latitude: donation.latitude || hub.latitude, longitude: donation.longitude || hub.longitude }, hub),
        urgency: 4,
        matchableQty: Number(donation.quantity || 0),
        collectionPoint: { id: `donor:${donation.id}`, name: 'Donor pickup', address: `${donation.latitude ?? '—'}, ${donation.longitude ?? '—'}`, latitude: donation.latitude, longitude: donation.longitude },
        shelter: hub,
      });
    });

    const communityNeeds = isDemo() ? readStore('br-community-needs', []) : await request('/community-requests');
    communityNeeds.filter((need) => !need.fulfilled).forEach((need) => {
      let hub = cps[0];
      if (need.latitude != null && need.longitude != null && cps.length) {
        hub = [...cps].sort((a, b) => haversineKm({ latitude: need.latitude, longitude: need.longitude }, a) - haversineKm({ latitude: need.latitude, longitude: need.longitude }, b))[0];
      }
      if (!hub) return;
      list.push({
        id: `need-run:${need.id}`,
        kind: 'HUB_TO_NEED',
        itemType: need.itemType,
        distanceKm: haversineKm(hub, { latitude: need.latitude, longitude: need.longitude }),
        urgency: Number(need.urgency || 3),
        matchableQty: Number(need.quantity || 0),
        collectionPoint: hub,
        shelter: { id: need.id, name: need.title || 'Community request', address: need.address || `${need.latitude}, ${need.longitude}`, latitude: need.latitude, longitude: need.longitude },
      });
    });

    writeStore('br-last-hubs', cps);
    writeStore('br-last-shelters', shelters);
    return list.sort((a, b) => b.urgency - a.urgency || a.distanceKm - b.distanceKm);
  },
  requestRun: async (match) => {
    if (match.kind === 'DONOR_PICKUP' || match.kind === 'HUB_TO_NEED') {
      if (!isDemo()) {
        const volunteerId = await actorId();
        return request('/community-runs', {
          method: 'POST',
          headers: { 'X-Actor-Id': volunteerId },
          body: JSON.stringify({
            itemType: match.itemType, quantity: Number(match.matchableQty), urgency: match.urgency,
            distanceKm: match.distanceKm, collectionPoint: match.collectionPoint, shelter: match.shelter,
          }),
        });
      }
      const run = {
        id: `run-${Date.now()}`,
        kind: match.kind,
        itemType: match.itemType,
        quantity: match.matchableQty,
        urgency: match.urgency,
        status: 'PENDING',
        distanceKm: match.distanceKm,
        createdAt: new Date().toISOString(),
        volunteer: { name: isDemo() ? 'Demo Volunteer' : 'Current Volunteer' },
        collectionPoint: match.collectionPoint,
        shelter: match.shelter,
      };
      writeStore('br-my-runs', [run, ...readStore('br-my-runs')]);
      writeStore('br-run-requests', [run, ...readStore('br-run-requests')]);
      return run;
    }

    if (!isDemo()) {
      const volunteerId = await actorId();
      const claim = await request('/claims', {
        method: 'POST',
        headers: {
          'X-Actor-Id': volunteerId,
          'Idempotency-Key': uuid(),
        },
        body: JSON.stringify({
          cpId: match.collectionPoint.id,
          itemType: match.itemType,
          shelterId: match.shelter.id,
          quantity: Number(match.matchableQty),
          requestVersion: match.shelterRequestVersion || 1,
        }),
      });

      const run = {
        id: claim.claimId,
        itemType: claim.itemType,
        quantity: claim.quantity,
        urgency: match.urgency,
        status: claimStatus(claim.status),
        distanceKm: match.distanceKm,
        createdAt: claim.createdAt,
        volunteer: { name: 'Current Volunteer' },
        collectionPoint: match.collectionPoint,
        shelter: match.shelter,
        expiresAt: claim.expiresAt,
      };
      writeStore('br-my-runs', [run, ...readStore('br-my-runs')]);
      return run;
    }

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
    writeStore('br-my-runs', [run, ...seedOnce('br-my-runs', INITIAL_RUN_REQUESTS)]);
    writeStore('br-run-requests', [run, ...seedOnce('br-run-requests', INITIAL_RUN_REQUESTS)]);
    return run;
  },
  getMyRuns: async () => {
    if (isDemo()) return readStore('br-my-runs');
    const volunteerId = await actorId();
    const [claims, communityRuns] = await Promise.all([
      request('/claims/mine', { headers: { 'X-Actor-Id': volunteerId } }),
      request('/community-runs/mine', { headers: { 'X-Actor-Id': volunteerId } }),
    ]);
    const claimRuns = claims.map((claim) => {
      const collectionPoints = readStore('br-last-hubs', []);
      const shelters = readStore('br-last-shelters', []);
      return {
        id: claim.claimId,
        itemType: claim.itemType,
        quantity: claim.quantity,
        status: claimStatus(claim.status),
        distanceKm: null,
        createdAt: claim.createdAt,
        expiresAt: claim.expiresAt,
        volunteer: { name: 'Current Volunteer' },
        collectionPoint: collectionPoints.find((cp) => cp.id === claim.cpId) || { id: claim.cpId, name: claim.cpId, address: 'Collection point' },
        shelter: shelters.find((s) => s.id === claim.shelterId) || { id: claim.shelterId, name: claim.shelterId, address: 'Shelter' },
      };
    });
    return [...claimRuns, ...communityRuns.map((run) => ({
      id: run.id, itemType: run.itemType, quantity: run.quantity, urgency: run.urgency,
      status: run.status, distanceKm: run.distanceKm, createdAt: run.createdAt,
      volunteer: { name: run.volunteerId || 'Volunteer' }, collectionPoint: run.collectionPoint, shelter: run.shelter,
    }))];
  },
  updateRun: async (id, status) => {
    if (!isDemo()) {
      if (String(id).startsWith('community-run-')) {
        const volunteerId = await actorId();
        return request(`/community-runs/${encodeURIComponent(id)}/status?status=${encodeURIComponent(status)}`, {
          method: 'POST', headers: { 'X-Actor-Id': volunteerId },
        });
      }
      const volunteerId = await actorId();
      const endpoint = status === 'IN_TRANSIT' ? `/claims/${encodeURIComponent(id)}/pickup`
        : status === 'DELIVERED' ? `/claims/${encodeURIComponent(id)}/deliver`
          : status === 'DECLINED' ? `/claims/${encodeURIComponent(id)}/cancel` : null;
      if (!endpoint) throw new Error('Unsupported run status update.');
      return request(endpoint, { method: 'POST', headers: { 'X-Actor-Id': volunteerId } });
    }

    const update = (arr) => arr.map((r) => (r.id === id ? { ...r, status } : r));
    writeStore('br-my-runs', update(seedOnce('br-my-runs', INITIAL_RUN_REQUESTS)));
    writeStore('br-run-requests', update(seedOnce('br-run-requests', INITIAL_RUN_REQUESTS)));
    return { ok: true };
  },

  // Manager inbox & run approvals
  getDonationsInbox: async () => {
    if (isDemo()) return seedOnce('br-donations-inbox', INITIAL_DONATIONS_INBOX);
    const [donations, points] = await Promise.all([
      request('/donations?status=SUBMITTED'),
      api.getCollectionPoints(),
    ]);
    return donations.map((d) => mapDonation(d, points));
  },
  confirmDonation: async (id) => {
    if (!isDemo()) {
      const coordinatorId = await actorId();
      return request(`/donations/${encodeURIComponent(id)}/confirm`, {
        method: 'POST',
        headers: { 'X-Actor-Id': coordinatorId },
      });
    }
    writeStore('br-donations-inbox', seedOnce('br-donations-inbox', INITIAL_DONATIONS_INBOX).filter((d) => d.id !== id));
    return { ok: true };
  },
  getRunRequests: async () => {
    if (isDemo()) return seedOnce('br-run-requests', INITIAL_RUN_REQUESTS).filter((r) => r.status === 'PENDING');
    const [claims, communityRuns, points, shelters] = await Promise.all([
      request('/claims?status=REQUESTED'), request('/community-runs?status=PENDING'), api.getCollectionPoints(), api.getShelters(),
    ]);
    return [...claims.map((claim) => ({
      id: claim.claimId,
      itemType: claim.itemType,
      quantity: claim.quantity,
      urgency: shelters.find((s) => String(s.id) === String(claim.shelterId))?.urgency ?? 1,
      status: 'PENDING',
      createdAt: claim.createdAt,
      volunteer: { name: claim.volunteerId || 'Volunteer' },
      collectionPoint: points.find((p) => String(p.id) === String(claim.cpId)) || { id: claim.cpId, name: claim.cpId },
      shelter: shelters.find((s) => String(s.id) === String(claim.shelterId)) || { id: claim.shelterId, name: claim.shelterId },
    })), ...communityRuns.map((run) => ({
      id: run.id, itemType: run.itemType, quantity: run.quantity, urgency: run.urgency,
      status: 'PENDING', createdAt: run.createdAt, volunteer: { name: run.volunteerId || 'Volunteer' },
      collectionPoint: run.collectionPoint, shelter: run.shelter,
    }))];
  },
  decideRunRequest: async (id, decision) => {
    if (!isDemo()) {
      if (String(id).startsWith('community-run-')) {
        return request(`/community-runs/${encodeURIComponent(id)}/decision?decision=${encodeURIComponent(decision)}`, { method: 'POST' });
      }
      const coordinatorId = await actorId();
      return request(`/claims/${encodeURIComponent(id)}/${decision === 'APPROVE' ? 'approve' : 'decline'}`, {
        method: 'POST', headers: { 'X-Actor-Id': coordinatorId },
      });
    }
    const nextStatus = decision === 'APPROVE' ? 'APPROVED' : 'DECLINED';
    writeStore('br-run-requests', seedOnce('br-run-requests', INITIAL_RUN_REQUESTS).filter((r) => r.id !== id));
    writeStore('br-my-runs', seedOnce('br-my-runs', INITIAL_RUN_REQUESTS).map((r) => (r.id === id ? { ...r, status: nextStatus } : r)));
    return { ok: true };
  },
  getCommunityRequests: async () => {
    if (isDemo()) return readStore('br-community-needs');
    return request('/community-requests');
  },
  createCommunityRequest: async ({ title, address, itemType, quantity, urgency = 3, latitude, longitude }) => {
    if (isDemo()) {
      const entry = { id: `need-${Date.now()}`, title, address, itemType, quantity: Number(quantity), urgency: Number(urgency), latitude, longitude, fulfilled: false };
      writeStore('br-community-needs', [entry, ...readStore('br-community-needs')]);
      return entry;
    }
    const volunteerId = await actorId();
    return request('/community-requests', {
      method: 'POST', headers: { 'X-Actor-Id': volunteerId },
      body: JSON.stringify({ title, address, itemType, quantity: Number(quantity), urgency: Number(urgency), latitude, longitude }),
    });
  },
};

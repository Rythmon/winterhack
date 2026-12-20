import { fetchAuthSession } from 'aws-amplify/auth';
import { getLocalMember, localTestEnabled } from './localTestSession.js';

const API_BASE_URL = import.meta.env.DEV
  ? '/api'
  : (import.meta.env.VITE_API_BASE_URL || 'https://wg31d4btjd.execute-api.ap-southeast-2.amazonaws.com').replace(/\/$/, '');
export const canonicalFlowEnabled = true;

const uuid = () => globalThis.crypto.randomUUID();
const rows = (value) => Array.isArray(value) ? value : (value?.items ?? []);

async function request(path, options = {}) {
  let authHeaders;
  if (localTestEnabled) {
    const member = getLocalMember();
    if (!member) throw new Error('Sign in with a local test account.');
    authHeaders = { 'X-Local-User': member.id, 'X-Local-Role': member.role };
  } else {
    const session = await fetchAuthSession();
    const accessToken = session.tokens?.accessToken?.toString();
    if (!accessToken) throw new Error('Your session expired. Please sign in again.');
    authHeaders = { Authorization: `Bearer ${accessToken}` };
  }

  const response = await fetch(`${API_BASE_URL}${path}`, {
    ...options,
    headers: {
      'Content-Type': 'application/json',
      ...authHeaders,
      ...(options.headers || {}),
    },
  });

  if (!response.ok) {
    const body = await response.json().catch(() => null);
    const error = new Error(body?.message || body?.error || `Request failed (${response.status})`);
    error.status = response.status;
    throw error;
  }
  if (response.status === 204) return null;
  const body = await response.text();
  return body ? JSON.parse(body) : null;
}

const mapHub = (cp) => ({
  id: cp.cpId ?? cp.id,
  name: cp.name,
  address: cp.address || 'Hub location',
  latitude: cp.lat ?? cp.latitude,
  longitude: cp.lng ?? cp.longitude,
  totalStock: Object.values(cp.stockSummary || {}).reduce((sum, value) => sum + Number(value || 0), 0),
  stockSummary: cp.stockSummary || {},
});

const mapShelter = (s) => ({
  id: s.shelterId ?? s.id,
  name: s.name,
  address: s.address || 'Address pending',
  latitude: s.lat ?? s.latitude,
  longitude: s.lng ?? s.longitude,
  urgency: s.urgency ?? 1,
  clusterId: s.clusterId,
  requests: s.requests || [],
});

const mapDonation = (donation, hubs = []) => ({
  id: donation.donationId ?? donation.id,
  itemType: donation.itemType,
  quantity: Number(donation.qty ?? donation.quantity ?? 0),
  pickupNote: donation.note ?? '',
  status: donation.status,
  createdAt: donation.createdAt,
  latitude: donation.latitude,
  longitude: donation.longitude,
  collectionPoint: hubs.find((hub) => hub.id === donation.cpId) ?? { id: donation.cpId, name: donation.cpId },
  donor: { name: donation.donorId ?? 'Donor' },
});

const mapRun = (run) => ({
  ...run,
  id: run.runId ?? run.id,
  matchableQty: Number(run.qty ?? run.quantity ?? 0),
  quantity: Number(run.qty ?? run.quantity ?? 0),
  collectionPoint: run.collectionPoint ?? run.hub ?? { id: run.hubId, name: run.hubName ?? run.hubId },
  shelter: run.shelter ?? run.destination ?? { id: run.needId, name: run.destinationName ?? 'Destination', address: run.address },
  distanceKm: run.distanceKm ?? run.estimatedDistanceKm ?? null,
});

const query = (values) => {
  const qs = new URLSearchParams();
  Object.entries(values).forEach(([key, value]) => {
    if (value != null && value !== '') qs.set(key, String(value));
  });
  return qs.size ? `?${qs}` : '';
};

export const api = {
  getHealth: () => request('/health'),
  getSummary: () => request('/dashboard'),
  getCollectionPoints: async () => rows(await request('/collection-points')).map(mapHub),
  getStock: (cpId) => request(`/collection-points/${encodeURIComponent(cpId)}/stock`),
  getShelters: async () => rows(await request('/shelters')).map(mapShelter),
  getOpenNeeds: async () => rows(await request('/needs?status=OPEN')).map((need) => ({
    id: need.needId ?? need.id, name: need.destinationName ?? need.title,
    address: need.address, urgency: need.urgency,
  })),
  getShelterNeeds: async (shelterId) => (await request(`/shelters/${encodeURIComponent(shelterId)}`)).requests || [],
  saveShelterNeed: (shelterId, input) => request(`/shelters/${encodeURIComponent(shelterId)}/requests`, {
    method: 'PUT', body: JSON.stringify(input),
  }),

  createDonation: ({ collectionPointId, itemType, quantity, pickupNote, shortageId, latitude, longitude }) => request(
    `/collection-points/${encodeURIComponent(collectionPointId)}/donations`, {
      method: 'POST',
      headers: { 'Idempotency-Key': uuid() },
      body: JSON.stringify({ itemType, qty: Number(quantity), note: pickupNote || '', shortageId: shortageId || undefined, latitude, longitude }),
    },
  ),
  getMyDonations: async () => {
    const [donations, hubs] = await Promise.all([request('/donations/mine'), api.getCollectionPoints()]);
    return rows(donations).map((donation) => mapDonation(donation, hubs));
  },
  getDonationsInbox: async () => {
    const [donations, hubs, pickupStates] = await Promise.all([
      request('/donations?status=SUBMITTED'), api.getCollectionPoints(), request('/donations/pickup-states'),
    ]);
    return rows(donations).map((donation) => ({
      ...mapDonation(donation, hubs), pickupStatus: pickupStates?.[donation.donationId] ?? 'OPEN',
    }));
  },
  getReceivedDonations: async () => {
    const [donations, hubs] = await Promise.all([
      request('/donations?status=RECEIVED'), api.getCollectionPoints(),
    ]);
    return rows(donations).map((donation) => mapDonation(donation, hubs));
  },
  confirmDonation: (id) => request(`/donations/${encodeURIComponent(id)}/confirm`, { method: 'POST' }),

  getShortages: async () => rows(await request('/shortages?status=OPEN')),
  getMatches: async ({ lat, lng, radiusKm } = {}) => rows(await request(`/runs/nearby${query({ lat, lng, radiusKm })}`)).map(mapRun),
  getTakenRuns: async () => rows(await request('/runs/public?status=TAKEN,IN_TRANSIT'))
    .filter((run) => ['TAKEN', 'IN_TRANSIT'].includes(String(run.status).toUpperCase())).map(mapRun),
  getCompletedRuns: async () => rows(await request('/runs/public?status=DELIVERED'))
    .filter((run) => String(run.status).toUpperCase() === 'DELIVERED').map(mapRun),
  requestRun: (run) => request(`/runs/${encodeURIComponent(run.id)}/requests`, {
    method: 'POST', headers: { 'Idempotency-Key': uuid() }, body: '{}',
  }),
  getMyRuns: async () => rows(await request('/runs/mine')).map(mapRun),
  updateRun: (id, status, details = {}) => {
    const action = status === 'IN_TRANSIT' ? 'pickup' : status === 'DELIVERY_REPORTED' ? 'delivery-report' : null;
    if (!action) throw new Error('Unsupported run status update.');
    return request(`/runs/${encodeURIComponent(id)}/${action}`, { method: 'POST', body: JSON.stringify(details) });
  },
  backOffRun: (id) => request(`/runs/${encodeURIComponent(id)}/backoff`, { method: 'POST' }),
  getRunRequests: async (status = 'PENDING') => rows(await request(`/run-requests?status=${encodeURIComponent(status)}`)).map((entry) => ({
    ...mapRun(entry.run ?? entry),
    id: entry.requestId ?? entry.id,
    runId: entry.runId ?? entry.run?.runId,
    createdAt: entry.createdAt,
    volunteer: entry.volunteer ?? { name: entry.volunteerName ?? entry.volunteerId ?? 'Volunteer' },
  })).sort((a, b) => String(a.createdAt).localeCompare(String(b.createdAt)) || String(a.id).localeCompare(String(b.id))),
  decideRunRequest: (id, decision) => request(`/run-requests/${encodeURIComponent(id)}/decision`, {
    method: 'POST', body: JSON.stringify({ decision }),
  }),

  getContributionSummary: (runId) => request(`/runs/${encodeURIComponent(runId)}/contributions`),
  getContributorPromises: (runId) => request(`/runs/${encodeURIComponent(runId)}/contributions`),
  promiseContribution: (runId, amount) => {
    const value = Number(amount);
    if (!Number.isInteger(value) || value < 1) throw new Error('Enter a valid amount in rupees.');
    return request(`/runs/${encodeURIComponent(runId)}/contributions`, {
      method: 'POST', headers: { 'Idempotency-Key': uuid() }, body: JSON.stringify({ amount: value }),
    });
  },
  cancelContribution: (runId, promiseId) => request(
    `/runs/${encodeURIComponent(runId)}/contributions/${encodeURIComponent(promiseId)}`, { method: 'DELETE' },
  ),

  getCommunityRequests: async () => rows(await request('/needs')).map((need) => ({
    ...need, id: need.needId ?? need.id,
    title: need.destinationName ?? need.title,
    quantity: need.requestedQty ?? need.quantity,
  })),
  createCommunityRequest: ({ title, address, itemType, quantity, urgency = 3, latitude, longitude }) => request('/needs', {
    method: 'POST', headers: { 'Idempotency-Key': uuid() },
    body: JSON.stringify({ destinationName: title, address, itemType, requestedQty: Number(quantity), urgency, latitude, longitude }),
  }),
  getDeliveryReports: async (status = 'PENDING') => rows(await request(`/delivery-reports?status=${encodeURIComponent(status)}`)),
  decideDeliveryReport: (id, decision) => request(`/delivery-reports/${encodeURIComponent(id)}/decision`, {
    method: 'POST', body: JSON.stringify({ decision }),
  }),

  getVolunteerRoleRequest: async () => rows(await request('/volunteer-applications/mine'))[0] ?? null,
  getVolunteerRoleRequests: async () => rows(await request('/volunteer-applications?status=PENDING')),
  requestVolunteerRole: () => request('/volunteer-applications', {
    method: 'POST', headers: { 'Idempotency-Key': uuid() }, body: '{}',
  }),
  decideVolunteerRoleRequest: (id, decision) => request(`/volunteer-applications/${encodeURIComponent(id)}/decision`, {
    method: 'POST', body: JSON.stringify({ decision }),
  }),

  getMyDonationRequests: () => request('/donation-requests/mine'),
  getNearbyDonationRequests: ({ lat, lng, radiusKm } = {}) => request(`/donation-requests/nearby${query({ lat, lng, radiusKm })}`),
  getDonationRequestsInbox: () => request('/donation-requests/inbox'),
  createDonationRequest: (input) => request('/donation-requests', { method: 'POST', body: JSON.stringify(input) }),
  decideDonationRequest: (id, decision) => request(`/donation-requests/${encodeURIComponent(id)}/decision`, {
    method: 'POST', body: JSON.stringify({ decision }),
  }),
  getOptimizerPlan: (payload = {}) => request('/optimizer/plan', { method: 'POST', body: JSON.stringify(payload) }),
};

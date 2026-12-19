import { useEffect, useState } from 'react';
import { HashRouter, Navigate, Route, Routes, useNavigate } from 'react-router-dom';
import { api, canonicalFlowEnabled } from './api.js';
import AppLayout from './AppLayout.jsx';
import CollectionPointsPage from './CollectionPointsPage.jsx';
import DashboardPage from './DashboardPage.jsx';
import DeliveryReportsPage from './DeliveryReportsPage.jsx';
import DonatePage from './DonatePage.jsx';
import DonationRequestsPage from './DonationRequestsPage.jsx';
import DonationsInboxPage from './DonationsInboxPage.jsx';
import ErrorBoundary from './ErrorBoundary.jsx';
import ErrorPage from './ErrorPage.jsx';
import LandingPage from './LandingPage.jsx';
import MyDonationsPage from './MyDonationsPage.jsx';
import MyRunsPage from './MyRunsPage.jsx';
import ProfilePage from './ProfilePage.jsx';
import ShelterNeedsPage from './ShelterNeedsPage.jsx';
import VolunteerPage from './VolunteerPage.jsx';
import VolunteerRequestsPage from './VolunteerRequestsPage.jsx';
import { useAuth } from './context/AuthContext.jsx';
import { ROLE_HOME, normalizeRole } from './roles.js';

function AppRoutes() {
  const { member, loading, login, logout } = useAuth();
  const navigate = useNavigate();
  const [demoMode, setDemoMode] = useState(() => localStorage.getItem('blanket-run-demo') === 'true');
  const [demoRole, setDemoRole] = useState(() => localStorage.getItem('blanket-run-demo-role') || 'DONOR');
  const [selectedMemberRole, setSelectedMemberRole] = useState(null);
  const [badges, setBadges] = useState({});

  const memberRoles = [...new Set((member?.groups?.length ? member.groups : [member?.role]).map(normalizeRole))];
  const role = member
    ? (memberRoles.includes(selectedMemberRole) ? selectedMemberRole : memberRoles[0])
    : normalizeRole(demoRole);
  const user = member
    ? { id: member.id, name: member.name, role, email: member.email }
    : { name: `Demo ${normalizeRole(demoRole).replaceAll('_', ' ')}`, role: normalizeRole(demoRole) };

  useEffect(() => {
    if ((!member && !demoMode) || role !== 'INVENTORY_MANAGER') return undefined;
    let live = true;
    Promise.all([
      api.getDonationsInbox().catch(() => []),
      api.getRunRequests().catch(() => []),
      (canonicalFlowEnabled ? Promise.resolve([]) : api.getDonationRequestsInbox().catch(() => [])),
      (canonicalFlowEnabled ? api.getDeliveryReports().catch(() => []) : Promise.resolve([])),
    ]).then(([inbox, reqs, donReqs, deliveryReports]) => {
      if (!live) return;
      setBadges({
        '/inbox': inbox.length,
        '/requests': reqs.length,
        '/donation-requests': donReqs.length,
        '/deliveries': deliveryReports.length,
      });
    });
    return () => { live = false; };
  }, [member, demoMode, role]);

  if (loading) {
    return <div style={{ minHeight: '100vh', display: 'grid', placeItems: 'center' }}>Checking secure session&hellip;</div>;
  }

  const handleLogin = async ({ email, password }) => {
    const res = await login(email, password);
    const nextRole = normalizeRole(res?.member?.role);
    navigate(ROLE_HOME[nextRole] ?? '/', { replace: true });
  };

  const handleDemo = (selectedRole) => {
    const normalized = normalizeRole(selectedRole);
    localStorage.setItem('blanket-run-demo', 'true');
    localStorage.setItem('blanket-run-demo-role', normalized);
    setDemoRole(normalized);
    setDemoMode(true);
    navigate(ROLE_HOME[normalized] ?? '/', { replace: true });
  };

  const handleRoleChange = (nextRole) => {
    const normalized = normalizeRole(nextRole);
    if (demoMode) {
      localStorage.setItem('blanket-run-demo-role', normalized);
      setDemoRole(normalized);
    } else if (memberRoles.includes(normalized)) {
      setSelectedMemberRole(normalized);
    }
  };

  const handleLogout = async () => {
    localStorage.removeItem('blanket-run-demo');
    setDemoMode(false);
    if (member) await logout();
    navigate('/', { replace: true });
  };

  if (!member && !demoMode) {
    return <LandingPage onLogin={handleLogin} onDemo={handleDemo} />;
  }

  const only = (roles, el) => (roles.includes(role) ? el : <Navigate to={ROLE_HOME[role]} replace />);

  return (
    <Routes>
      <Route
        element={
          <AppLayout
            user={user}
            badges={badges}
            onRoleChange={demoMode || memberRoles.length > 1 ? handleRoleChange : undefined}
            roleOptions={demoMode ? undefined : memberRoles}
            demoMode={demoMode}
            onLogout={handleLogout}
          />
        }
      >
        <Route index element={only(['INVENTORY_MANAGER'], <DashboardPage />)} />
        <Route path="donate" element={only(['DONOR'], <DonatePage />)} />
        <Route path="my-donations" element={only(['DONOR'], <MyDonationsPage />)} />
        <Route path="runs" element={only(['VOLUNTEER', 'DONOR'], <VolunteerPage contributeOnly={role === 'DONOR'} currentUserId={user.id} />)} />
        <Route path="my-runs" element={only(['VOLUNTEER'], <MyRunsPage />)} />
        <Route path="raise" element={only(['VOLUNTEER'], <ShelterNeedsPage volunteerOnly />)} />
        <Route path="inbox" element={only(['INVENTORY_MANAGER'], <DonationsInboxPage />)} />
        <Route path="requests" element={only(['INVENTORY_MANAGER'], <VolunteerRequestsPage />)} />
        <Route path="deliveries" element={canonicalFlowEnabled ? only(['INVENTORY_MANAGER'], <DeliveryReportsPage />) : <Navigate to="/" replace />} />
        <Route path="donation-requests" element={canonicalFlowEnabled ? <Navigate to="/" replace /> : only(['INVENTORY_MANAGER'], <DonationRequestsPage />)} />
        <Route path="hubs" element={only(['INVENTORY_MANAGER'], <CollectionPointsPage />)} />
        <Route path="shelters" element={only(['INVENTORY_MANAGER'], <ShelterNeedsPage />)} />
        <Route path="profile" element={<ProfilePage user={user} />} />
        <Route
          path="*"
          element={(
            <ErrorPage
              code="404"
              title="Page not found"
              message="That page does not exist or may have moved."
              actionLabel="Go to your home"
              onAction={() => navigate(ROLE_HOME[role] ?? '/', { replace: true })}
              secondaryLabel="Go back"
              onSecondary={() => navigate(-1)}
            />
          )}
        />
      </Route>
    </Routes>
  );
}

export default function App() {
  return (
    <ErrorBoundary>
      <HashRouter>
        <AppRoutes />
      </HashRouter>
    </ErrorBoundary>
  );
}

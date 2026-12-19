import { useEffect, useState } from 'react';
import { HashRouter, Navigate, Route, Routes, useNavigate } from 'react-router-dom';
import { api } from './api.js';
import AppLayout from './AppLayout.jsx';
import CollectionPointsPage from './CollectionPointsPage.jsx';
import DashboardPage from './DashboardPage.jsx';
import DonatePage from './DonatePage.jsx';
import DonationRequestsPage from './DonationRequestsPage.jsx';
import DonationsInboxPage from './DonationsInboxPage.jsx';
import ErrorBoundary from './ErrorBoundary.jsx';
import ErrorPage from './ErrorPage.jsx';
import LandingPage from './LandingPage.jsx';
import MyDonationsPage from './MyDonationsPage.jsx';
import MyRunsPage from './MyRunsPage.jsx';
import ProfilePage from './ProfilePage.jsx';
import RaiseRequestPage from './RaiseRequestPage.jsx';
import ShelterNeedsPage from './ShelterNeedsPage.jsx';
import ShelterPortalPage from './ShelterPortalPage.jsx';
import VolunteerPage from './VolunteerPage.jsx';
import VolunteerRequestsPage from './VolunteerRequestsPage.jsx';
import { useAuth } from './context/AuthContext.jsx';
import { ROLE_HOME, normalizeRole } from './roles.js';

function AppRoutes() {
  const { member, loading, login, logout } = useAuth();
  const navigate = useNavigate();
  const [demoMode, setDemoMode] = useState(() => localStorage.getItem('blanket-run-demo') === 'true');
  const [demoRole, setDemoRole] = useState(() => localStorage.getItem('blanket-run-demo-role') || 'DONOR');
  const [badges, setBadges] = useState({});

  const user = member
    ? { name: member.name, role: normalizeRole(member.role), email: member.email }
    : { name: `Demo ${normalizeRole(demoRole).replaceAll('_', ' ')}`, role: normalizeRole(demoRole) };

  const role = normalizeRole(user.role);

  useEffect(() => {
    if ((!member && !demoMode) || role !== 'INVENTORY_MANAGER') return undefined;
    let live = true;
    Promise.all([
      api.getDonationsInbox().catch(() => []),
      api.getRunRequests().catch(() => []),
      api.getDonationRequestsInbox().catch(() => []),
    ]).then(([inbox, reqs, donReqs]) => {
      if (!live) return;
      setBadges({
        '/inbox': inbox.length,
        '/requests': reqs.length,
        '/donation-requests': donReqs.length,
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
    localStorage.setItem('blanket-run-demo-role', normalized);
    setDemoRole(normalized);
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
            onRoleChange={demoMode ? handleRoleChange : undefined}
            onLogout={handleLogout}
          />
        }
      >
        <Route index element={only(['INVENTORY_MANAGER'], <DashboardPage />)} />
        <Route path="donate" element={only(['DONOR'], <DonatePage />)} />
        <Route path="my-donations" element={only(['DONOR'], <MyDonationsPage />)} />
        <Route path="runs" element={only(['VOLUNTEER'], <VolunteerPage />)} />
        <Route path="my-runs" element={only(['VOLUNTEER'], <MyRunsPage />)} />
        <Route path="raise" element={only(['VOLUNTEER'], <RaiseRequestPage />)} />
        <Route path="inbox" element={only(['INVENTORY_MANAGER'], <DonationsInboxPage />)} />
        <Route path="requests" element={only(['INVENTORY_MANAGER'], <VolunteerRequestsPage />)} />
        <Route path="donation-requests" element={only(['INVENTORY_MANAGER'], <DonationRequestsPage />)} />
        <Route path="hubs" element={only(['INVENTORY_MANAGER'], <CollectionPointsPage />)} />
        <Route path="shelters" element={only(['INVENTORY_MANAGER'], <ShelterNeedsPage />)} />
        <Route path="shelter" element={only(['SHELTER'], <ShelterPortalPage user={user} />)} />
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

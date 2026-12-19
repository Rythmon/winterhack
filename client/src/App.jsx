import { useState } from 'react';
import { BrowserRouter, Navigate, Route, Routes } from 'react-router-dom';
import AppLayout from './AppLayout.jsx';
import CollectionPointsPage from './CollectionPointsPage.jsx';
import DashboardPage from './DashboardPage.jsx';
import DonatePage from './DonatePage.jsx';
import DonationsInboxPage from './DonationsInboxPage.jsx';
import MyDonationsPage from './MyDonationsPage.jsx';
import MyRunsPage from './MyRunsPage.jsx';
import ProfilePage from './ProfilePage.jsx';
import ShelterNeedsPage from './ShelterNeedsPage.jsx';
import VolunteerPage from './VolunteerPage.jsx';
import VolunteerRequestsPage from './VolunteerRequestsPage.jsx';
import LandingPage from './pages/LandingPage.jsx';
import { useAuth } from './context/AuthContext.jsx';
import { ROLE_HOME, normalizeRole } from './roles.js';

export default function App() {
  const { member, loading, logout } = useAuth();
  const [demoMode, setDemoMode] = useState(() => localStorage.getItem('blanket-run-demo') === 'true');
  const [demoRole, setDemoRole] = useState(() => localStorage.getItem('blanket-run-demo-role') || 'DONOR');

  if (loading) {
    return <div style={{ minHeight: '100vh', display: 'grid', placeItems: 'center' }}>Checking secure session&hellip;</div>;
  }

  const enterDemo = () => {
    localStorage.setItem('blanket-run-demo', 'true');
    setDemoMode(true);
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
  };

  if (!member && !demoMode) {
    return <LandingPage onDemo={enterDemo} />;
  }

  const user = member
    ? { name: member.name, role: normalizeRole(member.role), email: member.email }
    : { name: `Demo ${normalizeRole(demoRole).replaceAll('_', ' ')}`, role: normalizeRole(demoRole) };

  const role = normalizeRole(user.role);
  const only = (roles, el) => (roles.includes(role) ? el : <Navigate to={ROLE_HOME[role]} replace />);

  return (
    <BrowserRouter>
      <Routes>
        <Route
          element={
            <AppLayout
              user={user}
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
          <Route path="inbox" element={only(['INVENTORY_MANAGER'], <DonationsInboxPage />)} />
          <Route path="requests" element={only(['INVENTORY_MANAGER'], <VolunteerRequestsPage />)} />
          <Route path="hubs" element={only(['INVENTORY_MANAGER'], <CollectionPointsPage />)} />
          <Route path="shelters" element={only(['INVENTORY_MANAGER'], <ShelterNeedsPage />)} />
          <Route path="profile" element={<ProfilePage user={user} />} />
          <Route path="*" element={<Navigate to={ROLE_HOME[role]} replace />} />
        </Route>
      </Routes>
    </BrowserRouter>
  );
}

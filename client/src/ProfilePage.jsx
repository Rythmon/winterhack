import { PageHead, roleLabel } from './ui.jsx';

export default function ProfilePage({ user }) {
  return (
    <>
      <PageHead eyebrow="Profile" title={user?.name ?? 'Your profile'} lede="Your account in Blanket Run." />
      <section className="panel"><div className="panel-body">
        <dl className="dl">
          <dt>Name</dt><dd>{user?.name ?? '\u2013'}</dd>
          <dt>Role</dt><dd>{roleLabel(user?.role)}</dd>
          {user?.email && (<><dt>Email</dt><dd>{user.email}</dd></>)}
        </dl>
      </div></section>
    </>
  );
}

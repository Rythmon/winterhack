import { BrandMark, Icon } from './ui.jsx';

export default function ErrorPage({
  code = '404',
  title = 'Page not found',
  message = 'That page does not exist or may have moved.',
  actionLabel = 'Go home',
  onAction,
  secondaryLabel,
  onSecondary,
}) {
  return (
    <div style={{ minHeight: '70vh', display: 'grid', placeItems: 'center', padding: '24px 16px' }}>
      <section className="panel" style={{ width: '100%', maxWidth: 520 }} aria-labelledby="err-title">
        <div className="panel-body" style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
            <BrandMark size={26} />
            <span className="eyebrow" style={{ marginBottom: 0 }}>Error {code}</span>
          </div>
          <h1 id="err-title" className="page-title" style={{ fontSize: 28 }}>{title}</h1>
          <p className="page-lede" style={{ marginTop: 0 }}>{message}</p>
          <div style={{ display: 'flex', flexWrap: 'wrap', gap: 10, marginTop: 4 }}>
            {onAction && (
              <button type="button" className="btn btn--primary" onClick={onAction}>
                <Icon name="home" size={16} />
                {actionLabel}
              </button>
            )}
            {secondaryLabel && onSecondary && (
              <button type="button" className="btn" onClick={onSecondary}>
                <Icon name="back" size={16} />
                {secondaryLabel}
              </button>
            )}
          </div>
        </div>
      </section>
    </div>
  );
}

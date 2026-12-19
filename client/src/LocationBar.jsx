import { coordsOf } from './geo.js';
import { Icon } from './ui.jsx';

/**
 * Shows where "nearby" is measured from, with a fallback area picker.
 * props: geo (from useGeo), areas: hubs/collection points with coordinates.
 */
export default function LocationBar({ geo, areas = [] }) {
  const options = areas.filter((a) => coordsOf(a));
  const pick = (e) => {
    const a = options.find((o) => String(o.id ?? o.name) === e.target.value);
    if (a) geo.setManual(coordsOf(a), a.name);
  };
  const located = geo.status === 'granted' || geo.status === 'manual';

  return (
    <div className="locbar" role="status">
      <span className="locbar-icon"><Icon name="locate" size={16} /></span>
      <div className="locbar-text">
        {geo.status === 'asking' && 'Finding your location\u2026'}
        {located && (<>Nearby is measured from <strong>{geo.label}</strong></>)}
        {geo.status === 'denied' && 'Location is off. Choose an area to see what is nearby.'}
        {geo.status === 'unavailable' && 'This device cannot share a location. Choose an area instead.'}
        {geo.status === 'idle' && 'Share your location to sort by distance.'}
      </div>
      <div className="locbar-actions">
        {options.length > 0 && (
          <select className="select select--sm" aria-label="Choose an area" value="" onChange={pick}>
            <option value="">{located ? 'Change area' : 'Choose area'}</option>
            {options.map((o) => (
              <option key={o.id ?? o.name} value={o.id ?? o.name}>{o.name}</option>
            ))}
          </select>
        )}
        <button type="button" className="btn btn--sm" onClick={geo.request} disabled={geo.status === 'asking'}>
          Use my location
        </button>
      </div>
    </div>
  );
}

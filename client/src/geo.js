import { useCallback, useEffect, useState } from 'react';

// Accepts { latitude, longitude } or { lat, lng | lon }. Returns { lat, lng } or null.
export function coordsOf(p) {
  if (!p) return null;
  const lat = Number(p.latitude ?? p.lat);
  const lng = Number(p.longitude ?? p.lng ?? p.lon);
  return Number.isFinite(lat) && Number.isFinite(lng) && (lat !== 0 || lng !== 0) ? { lat, lng } : null;
}

// Great-circle distance in km, or null when either side has no coordinates.
export function kmFrom(from, to) {
  const a = from && 'lat' in from ? from : coordsOf(from);
  const b = coordsOf(to);
  if (!a || !b) return null;
  const rad = (d) => (d * Math.PI) / 180;
  const dLat = rad(b.lat - a.lat);
  const dLng = rad(b.lng - a.lng);
  const h = Math.sin(dLat / 2) ** 2 + Math.cos(rad(a.lat)) * Math.cos(rad(b.lat)) * Math.sin(dLng / 2) ** 2;
  return 6371 * 2 * Math.asin(Math.sqrt(h));
}

export const fmtKm = (km) => (km == null ? '' : km < 10 ? km.toFixed(1) : String(Math.round(km)));

const KEY = 'br.geo';
const read = () => {
  try {
    return JSON.parse(sessionStorage.getItem(KEY) || 'null');
  } catch {
    return null;
  }
};
const write = (v) => {
  try {
    sessionStorage.setItem(KEY, JSON.stringify(v));
  } catch {
    /* storage unavailable */
  }
};

/**
 * Where "nearby" is measured from.
 * status: idle | asking | granted | denied | unavailable | manual
 * Browser location first; if it is refused, the user picks a hub/area (setManual).
 */
export function useGeo() {
  const saved = read();
  const [state, setState] = useState(saved ?? { status: 'idle', coords: null, label: '' });

  const update = useCallback((next) => {
    setState(next);
    write(next);
  }, []);

  const request = useCallback(() => {
    if (!('geolocation' in navigator)) {
      update({ status: 'unavailable', coords: null, label: '' });
      return;
    }
    setState((s) => ({ ...s, status: 'asking' }));
    navigator.geolocation.getCurrentPosition(
      (pos) => update({ status: 'granted', coords: { lat: pos.coords.latitude, lng: pos.coords.longitude }, label: 'Your location' }),
      () => update({ status: 'denied', coords: null, label: '' }),
      { enableHighAccuracy: false, timeout: 8000, maximumAge: 300000 },
    );
  }, [update]);

  const setManual = useCallback((coords, label) => update({ status: 'manual', coords, label }), [update]);
  const clear = useCallback(() => update({ status: 'idle', coords: null, label: '' }), [update]);

  useEffect(() => {
    if (state.status !== 'idle') return undefined;
    const t = setTimeout(() => request(), 0);
    return () => clearTimeout(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  return { ...state, request, setManual, clear };
}

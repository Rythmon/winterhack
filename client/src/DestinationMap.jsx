import { useEffect, useRef } from 'react';
import L from 'leaflet';
import 'leaflet/dist/leaflet.css';

const TILES = 'https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png';

export default function DestinationMap({ latitude, longitude, centerLat, centerLng, onSelect }) {
  const node = useRef(null);
  const map = useRef(null);
  const marker = useRef(null);

  useEffect(() => {
    const instance = L.map(node.current, { scrollWheelZoom: false }).setView([centerLat, centerLng], 11);
    L.tileLayer(TILES, { attribution: '&copy; OpenStreetMap contributors', maxZoom: 19 }).addTo(instance);
    map.current = instance;
    return () => {
      instance.remove();
      map.current = null;
    };
    // Initial view only; the effects below update it when the hub or destination changes.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    const instance = map.current;
    if (!instance) return undefined;
    const choose = ({ latlng }) => onSelect(latlng.lat, latlng.lng);
    instance.on('click', choose);
    return () => instance.off('click', choose);
  }, [onSelect]);

  useEffect(() => {
    const instance = map.current;
    if (!instance || latitude != null && longitude != null) return;
    instance.setView([centerLat, centerLng], 11);
  }, [centerLat, centerLng, latitude, longitude]);

  useEffect(() => {
    const instance = map.current;
    if (!instance) return;
    if (latitude == null || longitude == null) {
      marker.current?.remove();
      marker.current = null;
      return;
    }
    if (!marker.current) {
      marker.current = L.circleMarker([latitude, longitude], {
        radius: 8, color: '#315f82', weight: 2, fillColor: '#315f82', fillOpacity: 0.55,
      }).addTo(instance);
    } else marker.current.setLatLng([latitude, longitude]);
    instance.setView([latitude, longitude], Math.max(instance.getZoom(), 13));
  }, [latitude, longitude]);

  return <div ref={node} className="map-box" role="application" aria-label="Choose shelter location on map" style={{ height: 260, marginTop: 10 }} />;
}

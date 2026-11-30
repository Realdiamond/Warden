import { useEffect, useRef } from "react";
import L from "leaflet";
import markerIcon from "leaflet/dist/images/marker-icon.png";
import markerIcon2x from "leaflet/dist/images/marker-icon-2x.png";
import markerShadow from "leaflet/dist/images/marker-shadow.png";

const icon = L.icon({
  iconUrl: markerIcon,
  iconRetinaUrl: markerIcon2x,
  shadowUrl: markerShadow,
  iconSize: [25, 41],
  iconAnchor: [12, 41],
  popupAnchor: [1, -34],
  shadowSize: [41, 41],
});

export interface Point {
  lat: number;
  lon: number;
  capturedAt: string;
  accuracyM?: number;
  place?: string;
}

export function LocationMap({ points }: { points: Point[] }) {
  const elRef = useRef<HTMLDivElement>(null);
  const mapRef = useRef<L.Map | null>(null);
  const layerRef = useRef<L.LayerGroup | null>(null);

  useEffect(() => {
    if (!elRef.current || mapRef.current) return;
    const map = L.map(elRef.current, { zoomControl: true, attributionControl: true }).setView(
      [9.082, 8.6753],
      6,
    ); // Nigeria overview
    // Standard OSM tiles, recolored dark via CSS filter (no API key required, unlike hosted dark
    // basemaps such as CartoDB's, which now gate free tiles behind an account).
    L.tileLayer("https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png", {
      attribution: "© OpenStreetMap contributors",
      maxZoom: 19,
      className: "map-tiles-dark",
    }).addTo(map);
    mapRef.current = map;
    layerRef.current = L.layerGroup().addTo(map);
    return () => {
      map.remove();
      mapRef.current = null;
      layerRef.current = null;
    };
  }, []);

  useEffect(() => {
    const map = mapRef.current;
    const layer = layerRef.current;
    if (!map || !layer) return;
    layer.clearLayers();
    if (points.length === 0) return;

    const latlngs = points.map((p) => [p.lat, p.lon] as [number, number]);
    const route = getComputedStyle(document.documentElement).getPropertyValue("--primary").trim() || "#0b6b57";
    // The trail, newest → oldest.
    L.polyline(latlngs, { color: route, weight: 4, opacity: 0.75 }).addTo(layer);

    const latest = points[0];
    // Accuracy radius around the latest fix, so "within N m" is visible on the map.
    if (latest.accuracyM && latest.accuracyM > 0) {
      L.circle([latest.lat, latest.lon], {
        radius: latest.accuracyM,
        color: route,
        weight: 1,
        opacity: 0.5,
        fillColor: route,
        fillOpacity: 0.12,
      }).addTo(layer);
    }
    // A small hollow dot marks where the trail starts (the oldest point in view).
    if (points.length > 1) {
      const start = points[points.length - 1];
      L.circleMarker([start.lat, start.lon], {
        radius: 5,
        color: route,
        weight: 2,
        fillColor: "#fff",
        fillOpacity: 1,
      })
        .addTo(layer)
        .bindPopup(`Earliest here: ${new Date(start.capturedAt).toLocaleString()}`);
    }

    const when = new Date(latest.capturedAt).toLocaleString();
    const popup = latest.place ? `<b>${latest.place}</b><br>${when}` : `Latest fix: ${when}`;
    L.marker([latest.lat, latest.lon], { icon }).addTo(layer).bindPopup(popup);
    map.setView([latest.lat, latest.lon], 15);
  }, [points]);

  return <div ref={elRef} className="map" data-testid="map" />;
}

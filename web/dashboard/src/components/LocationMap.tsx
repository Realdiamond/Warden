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

export interface Zone {
  id: string;
  name: string;
  lat: number;
  lon: number;
  radiusM: number;
}

export function LocationMap({
  points,
  zones = [],
  placingRadius = null,
  pendingCenter = null,
  onPick,
}: {
  points: Point[];
  zones?: Zone[];
  // When set, the map is in "place a zone" mode: clicking it reports a centre via onPick and shows
  // a preview circle of this radius (metres).
  placingRadius?: number | null;
  pendingCenter?: { lat: number; lon: number } | null;
  onPick?: (lat: number, lon: number) => void;
}) {
  const elRef = useRef<HTMLDivElement>(null);
  const mapRef = useRef<L.Map | null>(null);
  const layerRef = useRef<L.LayerGroup | null>(null);
  const zoneLayerRef = useRef<L.LayerGroup | null>(null);
  const onPickRef = useRef(onPick);
  onPickRef.current = onPick;
  const placingRef = useRef<boolean>(false);
  placingRef.current = placingRadius != null;

  useEffect(() => {
    if (!elRef.current || mapRef.current) return;
    const map = L.map(elRef.current, { zoomControl: true, attributionControl: true }).setView(
      [9.082, 8.6753],
      6,
    ); // Nigeria overview
    map.on("click", (e: L.LeafletMouseEvent) => {
      if (placingRef.current) onPickRef.current?.(e.latlng.lat, e.latlng.lng);
    });
    // Standard OSM tiles, recolored dark via CSS filter (no API key required, unlike hosted dark
    // basemaps such as CartoDB's, which now gate free tiles behind an account).
    L.tileLayer("https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png", {
      attribution: "© OpenStreetMap contributors",
      maxZoom: 19,
      className: "map-tiles-dark",
    }).addTo(map);
    mapRef.current = map;
    layerRef.current = L.layerGroup().addTo(map);
    zoneLayerRef.current = L.layerGroup().addTo(map);
    return () => {
      map.remove();
      mapRef.current = null;
      layerRef.current = null;
      zoneLayerRef.current = null;
    };
  }, []);

  // Draw the safe zones (and the pending one being placed) on their own layer, so they persist as
  // the trail/points update.
  useEffect(() => {
    const map = mapRef.current;
    const layer = zoneLayerRef.current;
    if (!map || !layer) return;
    layer.clearLayers();
    const warn = getComputedStyle(document.documentElement).getPropertyValue("--warn").trim() || "#e8b15a";
    for (const z of zones) {
      L.circle([z.lat, z.lon], { radius: z.radiusM, color: warn, weight: 2, fillColor: warn, fillOpacity: 0.1 })
        .addTo(layer)
        .bindTooltip(z.name, { permanent: true, direction: "center", className: "zone-label" });
    }
    if (pendingCenter && placingRadius != null) {
      L.circle([pendingCenter.lat, pendingCenter.lon], {
        radius: placingRadius,
        color: warn,
        weight: 2,
        dashArray: "6 5",
        fillColor: warn,
        fillOpacity: 0.12,
      }).addTo(layer);
    }
  }, [zones, pendingCenter, placingRadius]);

  // While placing, the cursor is a crosshair to signal "tap to drop".
  useEffect(() => {
    const el = elRef.current;
    if (el) el.style.cursor = placingRadius != null ? "crosshair" : "";
  }, [placingRadius]);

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

"use client";
import { useEffect, useRef } from "react";
import type { Map as LMap, LayerGroup } from "leaflet";
import { VERDICT_COLOR, VERDICT_LABEL, type Inspection } from "@/lib/api";

/** OpenStreetMap with one dot per inspection, coloured by verdict. */
export default function InspectionMap({ items, onPick }: { items: Inspection[]; onPick: (id: string) => void }) {
  const el = useRef<HTMLDivElement>(null);
  const map = useRef<LMap | null>(null);
  const layer = useRef<LayerGroup | null>(null);

  useEffect(() => {
    let cancelled = false;
    import("leaflet").then((L) => {
      if (cancelled || !el.current) return;
      if (!map.current) {
        map.current = L.map(el.current).setView([22.5, 79], 5);   // India
        L.tileLayer("https://tile.openstreetmap.org/{z}/{x}/{y}.png", {
          maxZoom: 18, attribution: "&copy; OpenStreetMap contributors",
        }).addTo(map.current);
        layer.current = L.layerGroup().addTo(map.current);
      }
      layer.current!.clearLayers();
      const pts = items.filter((i) => i.lat != null && i.lng != null);
      for (const i of pts) {
        L.circleMarker([i.lat!, i.lng!], { radius: 7, color: "#1e2a33", weight: 1.5, fillColor: VERDICT_COLOR[i.overall_verdict], fillOpacity: 0.9 })
          .bindTooltip(`${i.plate_number} · ${i.overall_verdict}`)
          .on("click", () => onPick(i.id))
          .addTo(layer.current!);
      }
      if (pts.length) map.current.fitBounds(L.latLngBounds(pts.map((i) => [i.lat!, i.lng!] as [number, number])), { maxZoom: 12, padding: [20, 20] });
    });
    return () => { cancelled = true; };
  }, [items, onPick]);

  useEffect(() => () => { map.current?.remove(); map.current = null; }, []);
  return <div id="map" ref={el} />;
}

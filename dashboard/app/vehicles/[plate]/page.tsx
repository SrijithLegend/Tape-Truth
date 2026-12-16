"use client";
import Link from "next/link";
import { use, useEffect, useState } from "react";
import Shell from "../../Shell";
import { api, fmt, VERDICT_COLOR, type Inspection } from "@/lib/api";

export default function Page({ params }: { params: Promise<{ plate: string }> }) {
  const { plate } = use(params);
  return <Shell><Body plate={decodeURIComponent(plate)} /></Shell>;
}

function Body({ plate }: { plate: string }) {
  const [items, setItems] = useState<Inspection[] | null>(null);
  const [err, setErr] = useState<string | null>(null);
  useEffect(() => {
    api<{ plate: string; inspections: Inspection[] }>(`/vehicles/${encodeURIComponent(plate)}/history`)
      .then((r) => setItems(r.inspections), (e) => setErr(e.message));
  }, [plate]);
  if (err) return <div className="card warn">{err}</div>;
  if (!items) return <div className="card muted">Loading…</div>;
  const latest = items[0];
  return (
    <section className="card">
      <h2 style={{ marginTop: 0 }}>{plate}{" "}
        {latest && <span className="badge" style={{ background: VERDICT_COLOR[latest.overall_verdict] }}>{latest.overall_verdict}</span>}
      </h2>
      <p className="muted">{items.length} inspection(s){latest && <> · latest {fmt(latest.captured_at)}</>}</p>
      <table>
        <thead><tr><th>Captured</th><th>Verdict</th><th>Sides (est. R_A)</th><th /></tr></thead>
        <tbody>
          {items.map((i) => (
            <tr key={i.id}>
              <td>{fmt(i.captured_at)}</td>
              <td><span className="badge" style={{ background: VERDICT_COLOR[i.overall_verdict] }}>{i.overall_verdict}</span></td>
              <td className="num">{i.measurements.map((m) => `${m.side} ${m.est_ra != null ? Math.round(m.est_ra) : "–"}`).join(" · ")}</td>
              <td><Link href={`/inspections/${i.id}`}>details</Link></td>
            </tr>
          ))}
        </tbody>
      </table>
    </section>
  );
}

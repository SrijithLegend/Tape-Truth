"use client";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { use, useEffect, useState } from "react";
import Shell from "../../Shell";
import { Plate, Sides, VerdictTag } from "../../ui";
import { api, fmt, type Inspection } from "@/lib/api";

export default function Page({ params }: { params: Promise<{ plate: string }> }) {
  const { plate } = use(params);
  return <Shell><Body plate={decodeURIComponent(plate)} /></Shell>;
}

function Body({ plate }: { plate: string }) {
  const router = useRouter();
  const [items, setItems] = useState<Inspection[] | null>(null);
  const [err, setErr] = useState<string | null>(null);
  useEffect(() => {
    api<{ plate: string; inspections: Inspection[] }>(`/vehicles/${encodeURIComponent(plate)}/history`)
      .then((r) => setItems(r.inspections), (e) => setErr(e.message));
  }, [plate]);
  if (err) return <p className="panel panel-pad error" role="alert">Couldn&apos;t load this vehicle: {err}</p>;
  if (!items) return <p className="panel empty">Loading vehicle history…</p>;
  const latest = items[0];
  return (
    <>
      <nav className="crumbs"><Link href="/">Inspections</Link></nav>
      <div className="page-head">
        <div style={{ display: "grid", gap: 10 }}>
          <div style={{ display: "flex", alignItems: "center", gap: 14, flexWrap: "wrap" }}>
            <Plate plate={plate} large link={false} />
            {latest && <VerdictTag v={latest.overall_verdict} big />}
          </div>
          <p className="muted">
            {items.length === 1 ? "1 inspection" : `${items.length} inspections`}
            {latest && <>. Latest on {fmt(latest.captured_at)}.</>}
          </p>
        </div>
      </div>
      <section className="panel">
        <div className="table-wrap">
          <table>
            <thead><tr><th>Captured</th><th>Verdict</th><th>Estimated R<sub>A</sub> by side</th><th /></tr></thead>
            <tbody>
              {items.map((i) => (
                <tr key={i.id} className="link" onClick={() => router.push(`/inspections/${i.id}`)}>
                  <td className="num">{fmt(i.captured_at)}</td>
                  <td><VerdictTag v={i.overall_verdict} /></td>
                  <td><Sides sides={i.measurements} /></td>
                  <td className="right">{i.disputed && <span className="flag bad">Disputed</span>}</td>
                </tr>
              ))}
            </tbody>
          </table>
          {!items.length && <p className="empty">No inspections recorded for this vehicle.</p>}
        </div>
      </section>
    </>
  );
}

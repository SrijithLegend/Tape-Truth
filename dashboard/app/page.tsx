"use client";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useCallback, useEffect, useState } from "react";
import dynamic from "next/dynamic";
import Shell from "./Shell";
import { api, fmt, VERDICT_COLOR, type Inspection, type Verdict } from "@/lib/api";

const InspectionMap = dynamic(() => import("./InspectionMap"), { ssr: false });
type Stats = { days: number; total: number; by_verdict: Partial<Record<Verdict, number>>; failure_rate: number | null };

export default function Dashboard() {
  return <Shell><Body /></Shell>;
}

function Body() {
  const router = useRouter();
  const [items, setItems] = useState<Inspection[]>([]);
  const [stats, setStats] = useState<Stats | null>(null);
  const [days, setDays] = useState(30);
  const [plate, setPlate] = useState("");
  const [verdict, setVerdict] = useState("");
  const [from, setFrom] = useState("");
  const [to, setTo] = useState("");
  const [err, setErr] = useState<string | null>(null);

  const load = useCallback(async () => {
    const q = new URLSearchParams();
    if (plate) q.set("plate", plate);
    if (verdict) q.set("verdict", verdict);
    if (from) q.set("from", new Date(from).toISOString());
    if (to) q.set("to", new Date(to + "T23:59:59").toISOString());
    try {
      const [list, s] = await Promise.all([api<Inspection[]>(`/inspections?${q}`), api<Stats>(`/stats/summary?days=${days}`)]);
      setItems(list); setStats(s); setErr(null);
    } catch (e) { setErr(e instanceof Error ? e.message : String(e)); }
  }, [plate, verdict, from, to, days]);

  useEffect(() => { load(); }, [load]);
  const pick = useCallback((id: string) => router.push(`/inspections/${id}`), [router]);

  return (
    <>
      <section className="stats">
        <div className="card stat"><div className="n">{stats?.total ?? "–"}</div><div className="l">Inspections, last {days} d</div></div>
        {(["PASS", "MARGINAL", "FAIL", "RETAKE"] as Verdict[]).map((v) => (
          <div key={v} className="card stat"><div className="n" style={{ color: VERDICT_COLOR[v] }}>{stats?.by_verdict[v] ?? 0}</div><div className="l">{v}</div></div>
        ))}
        <div className="card stat"><div className="n">{stats?.failure_rate == null ? "–" : `${(stats.failure_rate * 100).toFixed(1)}%`}</div><div className="l">Failure rate</div></div>
      </section>

      <section className="card filters">
        <label>Plate<input value={plate} onChange={(e) => setPlate(e.target.value)} placeholder="KA01AB1234" /></label>
        <label>Verdict
          <select value={verdict} onChange={(e) => setVerdict(e.target.value)}>
            <option value="">All</option>{["PASS", "MARGINAL", "FAIL", "RETAKE"].map((v) => <option key={v}>{v}</option>)}
          </select>
        </label>
        <label>From<input type="date" value={from} onChange={(e) => setFrom(e.target.value)} /></label>
        <label>To<input type="date" value={to} onChange={(e) => setTo(e.target.value)} /></label>
        <label>Stats window
          <select value={days} onChange={(e) => setDays(Number(e.target.value))}>{[7, 30, 90, 365].map((d) => <option key={d} value={d}>{d} days</option>)}</select>
        </label>
        {err && <span className="warn">{err}</span>}
      </section>

      <section className="card"><InspectionMap items={items} onPick={pick} /></section>

      <section className="card">
        <table>
          <thead><tr><th>Plate</th><th>Captured</th><th>Verdict</th><th>Sides</th><th>Record</th></tr></thead>
          <tbody>
            {items.map((i) => (
              <tr key={i.id}>
                <td><Link href={`/vehicles/${encodeURIComponent(i.plate_number)}`}>{i.plate_number}</Link></td>
                <td>{fmt(i.captured_at)}</td>
                <td><span className="badge" style={{ background: VERDICT_COLOR[i.overall_verdict] }}>{i.overall_verdict}</span></td>
                <td className="num">{i.measurements.map((m) => `${m.side} ${m.est_ra != null ? Math.round(m.est_ra) : "–"}`).join(" · ")}</td>
                <td>
                  <Link href={`/inspections/${i.id}`}>details</Link>{" "}
                  {!i.signature_ok && <span className="warn">signature invalid</span>}{" "}
                  {i.status !== "COMPLETE" && <span className="muted">frames pending</span>}{" "}
                  {i.disputed && <span className="warn">disputed</span>}
                </td>
              </tr>
            ))}
            {!items.length && <tr><td colSpan={5} className="muted">No inspections match.</td></tr>}
          </tbody>
        </table>
      </section>
    </>
  );
}

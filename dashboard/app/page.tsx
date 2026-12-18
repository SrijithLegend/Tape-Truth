"use client";
import { useRouter } from "next/navigation";
import { useCallback, useEffect, useState } from "react";
import dynamic from "next/dynamic";
import Shell from "./Shell";
import { Plate, Sides, VerdictTag } from "./ui";
import { api, fmt, session, VERDICT_COLOR, VERDICT_LABEL, VERDICTS, type Inspection, type Verdict } from "@/lib/api";

const InspectionMap = dynamic(() => import("./InspectionMap"), { ssr: false });
type Stats = { days: number; total: number; by_verdict: Partial<Record<Verdict, number>>; failure_rate: number | null };

export default function Dashboard() {
  return <Shell><Body /></Shell>;
}

function Body() {
  const router = useRouter();
  const [items, setItems] = useState<Inspection[] | null>(null);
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
    if (from) q.set("from", new Date(from + "T00:00:00").toISOString());   // local day, like "to"
    if (to) q.set("to", new Date(to + "T23:59:59").toISOString());
    try {
      const [list, s] = await Promise.all([api<Inspection[]>(`/inspections?${q}`), api<Stats>(`/stats/summary?days=${days}`)]);
      setItems(list); setStats(s); setErr(null);
    } catch (e) { setErr(e instanceof Error ? e.message : String(e)); }
  }, [plate, verdict, from, to, days]);

  useEffect(() => { load(); }, [load]);
  const open = useCallback((id: string) => router.push(`/inspections/${id}`), [router]);
  const filtered = plate || verdict || from || to;
  const fleet = session.user?.role === "fleet_owner";

  return (
    <>
      <div className="page-head">
        <div>
          <h1>{fleet ? "Your vehicles" : "Inspections"}</h1>
          <p className="muted">Reflective tape checks uploaded from inspectors&apos; phones.</p>
        </div>
        <label className="field">Summary period
          <select value={days} onChange={(e) => setDays(Number(e.target.value))}>
            {[7, 30, 90, 365].map((d) => <option key={d} value={d}>Last {d} days</option>)}
          </select>
        </label>
      </div>

      <Summary stats={stats} />

      <div className="split">
        <section className="panel">
          <div className="filters">
            <label className="field">Plate<input value={plate} onChange={(e) => setPlate(e.target.value.toUpperCase())} placeholder="KA01AB1234" size={12} /></label>
            <label className="field">Verdict
              <select value={verdict} onChange={(e) => setVerdict(e.target.value)}>
                <option value="">Any</option>
                {VERDICTS.map((v) => <option key={v} value={v}>{VERDICT_LABEL[v]}</option>)}
              </select>
            </label>
            <label className="field">From<input type="date" value={from} onChange={(e) => setFrom(e.target.value)} /></label>
            <label className="field">To<input type="date" value={to} onChange={(e) => setTo(e.target.value)} /></label>
            {filtered && (
              <button className="btn ghost" onClick={() => { setPlate(""); setVerdict(""); setFrom(""); setTo(""); }}>Clear filters</button>
            )}
          </div>
          {err && <p className="error panel-pad" role="alert">Couldn&apos;t load inspections: {err}</p>}
          <div className="table-wrap">
            <table>
              <thead><tr><th>Vehicle</th><th>Verdict</th><th>Estimated R<sub>A</sub> by side</th><th>Captured</th><th /></tr></thead>
              <tbody>
                {items?.map((i) => (
                  <tr key={i.id} className="link" onClick={() => open(i.id)}>
                    <td><Plate plate={i.plate_number} /></td>
                    <td><VerdictTag v={i.overall_verdict} /></td>
                    <td><Sides sides={i.measurements} /></td>
                    <td className="muted num">{fmt(i.captured_at)}</td>
                    <td className="right">
                      {!i.signature_ok && <span className="flag bad">Signature invalid</span>}
                      {i.disputed && <span className="flag bad">Disputed</span>}
                      {i.status !== "COMPLETE" && <span className="flag wait">Photos uploading</span>}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
            {items && !items.length && (
              <p className="empty">{filtered ? "No inspections match these filters." : "No inspections yet. They appear here once an inspector's phone syncs."}</p>
            )}
            {!items && !err && <p className="empty">Loading inspections…</p>}
          </div>
        </section>

        <section className="panel">
          <div className="panel-head"><h2>Where they were taken</h2></div>
          <InspectionMap items={items ?? []} onPick={open} />
        </section>
      </div>
    </>
  );
}

function Summary({ stats }: { stats: Stats | null }) {
  const total = stats?.total ?? 0;
  const rate = stats?.failure_rate;
  return (
    <section className="panel summary" aria-label="Summary">
      <div className="figure"><b>{stats ? total : "–"}</b><span>inspections</span></div>
      <div className="figure">
        <b style={{ color: rate ? VERDICT_COLOR.FAIL : undefined }}>{rate == null ? "–" : `${(rate * 100).toFixed(1)}%`}</b>
        <span>failed</span>
      </div>
      <div>
        <div className="bar" role="img" aria-label={VERDICTS.map((v) => `${VERDICT_LABEL[v]} ${stats?.by_verdict[v] ?? 0}`).join(", ")}>
          {total > 0 && VERDICTS.map((v) => {
            const n = stats?.by_verdict[v] ?? 0;
            return n ? <i key={v} style={{ width: `${(n / total) * 100}%`, background: VERDICT_COLOR[v] }} /> : null;
          })}
        </div>
        <div className="legend">
          {VERDICTS.map((v) => (
            <span key={v}><i className="dot" style={{ background: VERDICT_COLOR[v] }} />{VERDICT_LABEL[v]} <b>{stats?.by_verdict[v] ?? 0}</b></span>
          ))}
        </div>
      </div>
    </section>
  );
}

"use client";
import Link from "next/link";
import { use, useEffect, useState } from "react";
import Shell from "../../Shell";
import { api, fmt, session, VERDICT_COLOR, type Inspection } from "@/lib/api";

type Detail = Inspection & { record: Record<string, unknown>; record_hash: string };

export default function Page({ params }: { params: Promise<{ id: string }> }) {
  const { id } = use(params);
  return <Shell><Body id={id} /></Shell>;
}

function Body({ id }: { id: string }) {
  const [d, setD] = useState<Detail | null>(null);
  const [err, setErr] = useState<string | null>(null);
  const load = () => api<Detail>(`/inspections/${id}`).then(setD, (e) => setErr(String(e.message ?? e)));
  useEffect(() => { load(); }, [id]);   // eslint-disable-line react-hooks/exhaustive-deps
  const canDispute = ["supervisor", "admin"].includes(session.user?.role ?? "");

  if (err) return <div className="card warn">{err}</div>;
  if (!d) return <div className="card muted">Loading…</div>;
  return (
    <>
      <section className="card">
        <h2 style={{ marginTop: 0 }}>
          <Link href={`/vehicles/${encodeURIComponent(d.plate_number)}`}>{d.plate_number}</Link>{" "}
          <span className="badge" style={{ background: VERDICT_COLOR[d.overall_verdict] }}>{d.overall_verdict}</span>
        </h2>
        <p className="muted">
          Captured {fmt(d.captured_at)} (device clock) · received {fmt(d.server_received_at)} (server) · thresholds {d.threshold_version}
          {d.corrects_id && <> · corrects <Link href={`/inspections/${d.corrects_id}`}>{d.corrects_id.slice(0, 8)}</Link></>}
        </p>
        <p>
          Signature: {d.signature_ok ? "valid" : <span className="warn">INVALID</span>} · Frames: {d.status === "COMPLETE" ? "uploaded and hash-checked" : "pending"}
          {d.disputed && <> · <span className="warn">under dispute (frames retained)</span></>}
        </p>
        {canDispute && !d.disputed && (
          <button onClick={() => api(`/inspections/${id}/dispute`, { method: "POST" }).then(load, (e) => setErr(e.message))}>Mark disputed</button>
        )}
      </section>
      <section className="card">
        <table>
          <thead><tr><th>Side</th><th>Tape</th><th>Verdict</th><th>Est. R_A</th><th>Ratio</th><th>Card batch</th></tr></thead>
          <tbody>
            {d.measurements.map((m) => (
              <tr key={m.side}>
                <td>{m.side}</td><td>{m.tape_colour}</td>
                <td><span className="badge" style={{ background: VERDICT_COLOR[m.verdict] }}>{m.verdict}</span></td>
                <td className="num">{m.est_ra?.toFixed(0) ?? "–"}</td><td className="num">{m.ratio?.toFixed(3) ?? "–"}</td><td>{m.card_batch_id}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </section>
      <section className="card">
        <h3 style={{ marginTop: 0 }}>Signed record</h3>
        <p className="muted">SHA-256 {d.record_hash}</p>
        <pre>{JSON.stringify(d.record, null, 2)}</pre>
      </section>
    </>
  );
}

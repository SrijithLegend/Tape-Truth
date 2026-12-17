"use client";
import Link from "next/link";
import { use, useEffect, useState, type ReactNode } from "react";
import Shell from "../../Shell";
import { Plate, VerdictTag } from "../../ui";
import { api, fmt, session, VERDICT_COLOR, type Inspection } from "@/lib/api";

type Detail = Inspection & { record: Record<string, unknown>; record_hash: string };
type Rules = Record<string, { min_ra: number; marginal_band: number }>;

export default function Page({ params }: { params: Promise<{ id: string }> }) {
  const { id } = use(params);
  return <Shell><Body id={id} /></Shell>;
}

function Body({ id }: { id: string }) {
  const [d, setD] = useState<Detail | null>(null);
  const [rules, setRules] = useState<Rules>({});
  const [err, setErr] = useState<string | null>(null);
  const [confirming, setConfirming] = useState(false);
  const load = () => api<Detail>(`/inspections/${id}`).then(setD, (e) => setErr(String(e.message ?? e)));
  useEffect(() => { load(); }, [id]);   // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { api<{ thresholds: { rules: Rules } }>("/config/latest").then((c) => setRules(c.thresholds.rules), () => {}); }, []);
  const canDispute = ["supervisor", "admin"].includes(session.user?.role ?? "");

  if (err) return <p className="panel panel-pad error" role="alert">Couldn&apos;t load this inspection: {err}</p>;
  if (!d) return <p className="panel empty">Loading inspection…</p>;
  const framesOk = d.status === "COMPLETE";
  return (
    <>
      <nav className="crumbs"><Link href="/">Inspections</Link></nav>
      <div className="page-head">
        <div style={{ display: "grid", gap: 10 }}>
          <div style={{ display: "flex", alignItems: "center", gap: 14, flexWrap: "wrap" }}>
            <Plate plate={d.plate_number} large />
            <VerdictTag v={d.overall_verdict} big />
          </div>
          <p className="muted">Captured {fmt(d.captured_at)}. Judged with {d.threshold_version}.</p>
        </div>
        {canDispute && !d.disputed && (
          confirming ? (
            <div style={{ display: "flex", gap: 8, alignItems: "center" }}>
              <span className="muted">Keep its photos and flag it for review?</span>
              <button className="btn danger" onClick={() => api(`/inspections/${id}/dispute`, { method: "POST" }).then(load, (e) => setErr(e.message))}>Mark as disputed</button>
              <button className="btn ghost" onClick={() => setConfirming(false)}>Cancel</button>
            </div>
          ) : (
            <button className="btn ghost" onClick={() => setConfirming(true)}>Mark as disputed</button>
          )
        )}
      </div>

      <div className="split">
        <section className="panel">
          <div className="panel-head"><h2>Measurements</h2></div>
          <div className="table-wrap">
            <table>
              <thead><tr><th>Side</th><th>Tape</th><th>Verdict</th><th className="right">Est. R<sub>A</sub></th><th>Against minimum</th><th className="right">Ratio</th></tr></thead>
              <tbody>
                {d.measurements.map((m) => {
                  const r = rules[m.tape_colour];
                  const scale = r ? r.min_ra * 2 : 0;
                  return (
                    <tr key={m.side}>
                      <td style={{ textTransform: "capitalize", fontWeight: 700 }}>{m.side}</td>
                      <td style={{ textTransform: "capitalize" }}>{m.tape_colour}</td>
                      <td><VerdictTag v={m.verdict} /></td>
                      <td className="right num"><b>{m.est_ra?.toFixed(0) ?? "–"}</b></td>
                      <td>
                        {r && m.est_ra != null ? (
                          <div className="meter" title={`Minimum ${r.min_ra}`}>
                            <i style={{ width: `${Math.min(100, (m.est_ra / scale) * 100)}%`, background: VERDICT_COLOR[m.verdict] }} />
                            <b style={{ left: "50%" }} />
                          </div>
                        ) : <span className="muted">–</span>}
                      </td>
                      <td className="right num muted">{m.ratio?.toFixed(3) ?? "–"}</td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
          <p className="muted" style={{ margin: 0, padding: "12px 20px", fontSize: 13, borderTop: "1px solid var(--line)" }}>
            R<sub>A</sub> in cd/lx/m². The black tick marks the minimum for that tape colour. Card batch {d.measurements[0]?.card_batch_id ?? "–"}.
          </p>
        </section>

        <section className="panel">
          <div className="panel-head"><h2>Evidence</h2></div>
          <ul className="checks">
            <Check ok={d.signature_ok} title={d.signature_ok ? "Signature valid" : "Signature invalid"}
              note={d.signature_ok ? "Signed by the inspector's registered phone." : "This record may have been altered after capture."} />
            <Check ok={framesOk} wait={!framesOk} title={framesOk ? "Photos stored" : "Photos still uploading"}
              note={framesOk ? "Both photos match the hashes in the signed record." : "The phone will finish the upload when it's online."} />
            <Check ok title="Received by server" note={fmt(d.server_received_at)} />
            {d.disputed && <Check ok={false} title="Under dispute" note="Photos are kept past the normal retention period." />}
            {d.corrects_id && <Check ok title="Corrects an earlier record" note={<Link href={`/inspections/${d.corrects_id}`}>View the original</Link>} />}
          </ul>
        </section>
      </div>

      <details className="panel">
        <summary>Signed record</summary>
        <p className="hash" style={{ margin: 0, padding: "12px 20px 0" }}>SHA-256 {d.record_hash}</p>
        <pre>{JSON.stringify(d.record, null, 2)}</pre>
      </details>
    </>
  );
}

function Check({ ok, wait, title, note }: { ok: boolean; wait?: boolean; title: string; note: ReactNode }) {
  const bg = wait ? "var(--retake)" : ok ? "var(--pass)" : "var(--fail)";
  return (
    <li>
      <span className="mark" style={{ background: bg }} aria-hidden>{wait ? "…" : ok ? "✓" : "!"}</span>
      <span><b>{title}</b><small>{note}</small></span>
    </li>
  );
}

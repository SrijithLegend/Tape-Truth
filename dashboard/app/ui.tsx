import Link from "next/link";
import { VERDICT_COLOR, VERDICT_LABEL, VERDICT_TEXT, type Side, type Verdict } from "@/lib/api";

export function VerdictTag({ v, big }: { v: Verdict; big?: boolean }) {
  if (big) {
    return (
      <span className="verdict big" style={{ background: v === "MARGINAL" ? VERDICT_TEXT[v] : VERDICT_COLOR[v] }}>
        <i className="dot" />{VERDICT_LABEL[v]}
      </span>
    );
  }
  return (
    <span className="verdict" style={{ color: VERDICT_TEXT[v] }}>
      <i className="dot" style={{ background: VERDICT_COLOR[v] }} />{VERDICT_LABEL[v]}
    </span>
  );
}

export function Plate({ plate, large, link = true }: { plate: string; large?: boolean; link?: boolean }) {
  const cls = large ? "plate lg" : "plate";
  if (!link) return <span className={cls}>{plate}</span>;
  return (
    <Link className={cls} href={`/vehicles/${encodeURIComponent(plate)}`} onClick={(e) => e.stopPropagation()}>
      {plate}
    </Link>
  );
}

/** "rear 312  left 280" with each side's R_A coloured by its own verdict. */
export function Sides({ sides }: { sides: Side[] }) {
  return (
    <span className="sides">
      {sides.map((m) => (
        <span key={m.side} title={`${m.side}: ${VERDICT_LABEL[m.verdict]}`}>
          <small>{m.side}</small>
          <b style={{ color: VERDICT_TEXT[m.verdict] }}>{m.est_ra != null ? Math.round(m.est_ra) : "–"}</b>
        </span>
      ))}
    </span>
  );
}

// Thin client for backend/api/main.py. Token lives in localStorage; every call is role-scoped server-side.
export const API = process.env.NEXT_PUBLIC_API_URL ?? "http://localhost:8000";

export type Verdict = "PASS" | "MARGINAL" | "RETAKE" | "FAIL";
export type Side = { side: string; tape_colour: string; est_ra: number | null; ratio: number | null; verdict: Verdict; card_batch_id: string };
export type Inspection = {
  id: string; plate_number: string; lat: number | null; lng: number | null; captured_at: string;
  overall_verdict: Verdict; threshold_version: string; status: string; signature_ok: boolean;
  disputed: boolean; corrects_id: string | null; server_received_at: string; measurements: Side[];
};
export type User = { id: string; role: string; org_id: string; name: string };

export const session = {
  get token() { return typeof window === "undefined" ? null : localStorage.getItem("tt_token"); },
  get user(): User | null { const u = typeof window === "undefined" ? null : localStorage.getItem("tt_user"); return u ? JSON.parse(u) : null; },
  set(token: string, user: User) { localStorage.setItem("tt_token", token); localStorage.setItem("tt_user", JSON.stringify(user)); },
  clear() { localStorage.removeItem("tt_token"); localStorage.removeItem("tt_user"); },
};

export class ApiError extends Error { constructor(public status: number, msg: string) { super(msg); } }

export async function api<T>(path: string, init: RequestInit = {}): Promise<T> {
  const headers: Record<string, string> = { "Content-Type": "application/json" };
  if (session.token) headers.Authorization = `Bearer ${session.token}`;
  const r = await fetch(API + path, { ...init, headers: { ...headers, ...(init.headers as Record<string, string>) } });
  if (r.status === 401 && typeof window !== "undefined" && !path.startsWith("/auth")) {
    session.clear(); window.location.href = "/login";
  }
  if (!r.ok) {
    const body = await r.json().catch(() => ({}));
    throw new ApiError(r.status, typeof body.detail === "string" ? body.detail : JSON.stringify(body.detail ?? r.statusText));
  }
  return r.json();
}

export const VERDICTS: Verdict[] = ["PASS", "MARGINAL", "FAIL", "RETAKE"];
export const VERDICT_COLOR: Record<Verdict, string> = { PASS: "#1f7a4d", MARGINAL: "#f2b705", RETAKE: "#64707a", FAIL: "#c8241c" };
/** Darker text colour for verdicts whose fill is too light to read on white. */
export const VERDICT_TEXT: Record<Verdict, string> = { ...VERDICT_COLOR, MARGINAL: "#8a6100" };
export const VERDICT_LABEL: Record<Verdict, string> = { PASS: "Pass", MARGINAL: "Marginal", FAIL: "Fail", RETAKE: "Retake" };
export const fmt = (iso: string) => new Date(iso).toLocaleString("en-IN", { dateStyle: "medium", timeStyle: "short" });

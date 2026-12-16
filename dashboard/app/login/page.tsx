"use client";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { api, session, type User } from "@/lib/api";

export default function Login() {
  const router = useRouter();
  const [phone, setPhone] = useState("+91");
  const [code, setCode] = useState("");
  const [sent, setSent] = useState(false);
  const [devCode, setDevCode] = useState<string | null>(null);
  const [err, setErr] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function run(f: () => Promise<void>) {
    setBusy(true); setErr(null);
    try { await f(); } catch (e) { setErr(e instanceof Error ? e.message : String(e)); } finally { setBusy(false); }
  }
  const send = () => run(async () => {
    const r = await api<{ sent: boolean; dev_code?: string }>("/auth/otp/request", { method: "POST", body: JSON.stringify({ phone }) });
    setSent(true); setDevCode(r.dev_code ?? null);
  });
  const verify = () => run(async () => {
    const r = await api<{ token: string; user: User }>("/auth/otp/verify", { method: "POST", body: JSON.stringify({ phone, code }) });
    session.set(r.token, r.user);
    router.replace("/");
  });

  return (
    <div className="card login">
      <h2 style={{ margin: 0 }}>Tape-Truth</h2>
      <span className="muted">Supervisors and fleet owners sign in with their registered phone.</span>
      <label>Phone<input value={phone} disabled={sent} onChange={(e) => setPhone(e.target.value)} /></label>
      {sent ? (
        <>
          <label>6-digit code<input value={code} inputMode="numeric" onChange={(e) => setCode(e.target.value.replace(/\D/g, "").slice(0, 6))} /></label>
          {devCode && <span className="muted">Dev server code: {devCode}</span>}
          <button onClick={verify} disabled={busy || code.length !== 6}>Verify</button>
          <button className="secondary" onClick={() => { setSent(false); setCode(""); }}>Change number</button>
        </>
      ) : (
        <button onClick={send} disabled={busy || phone.length < 10}>Send code</button>
      )}
      {err && <span className="warn">{err}</span>}
    </div>
  );
}

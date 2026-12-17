"use client";
import { useRouter } from "next/navigation";
import { useState, type FormEvent } from "react";
import { api, session, type User } from "@/lib/api";

export default function Login() {
  const router = useRouter();
  const [phone, setPhone] = useState("+91");
  const [code, setCode] = useState("");
  const [sent, setSent] = useState(false);
  const [devCode, setDevCode] = useState<string | null>(null);
  const [err, setErr] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function run(e: FormEvent, f: () => Promise<void>) {
    e.preventDefault();
    setBusy(true); setErr(null);
    try { await f(); } catch (x) { setErr(x instanceof Error ? x.message : String(x)); } finally { setBusy(false); }
  }
  const send = (e: FormEvent) => run(e, async () => {
    const r = await api<{ sent: boolean; dev_code?: string }>("/auth/otp/request", { method: "POST", body: JSON.stringify({ phone }) });
    setSent(true); setDevCode(r.dev_code ?? null);
  });
  const verify = (e: FormEvent) => run(e, async () => {
    const r = await api<{ token: string; user: User }>("/auth/otp/verify", { method: "POST", body: JSON.stringify({ phone, code }) });
    session.set(r.token, r.user);
    router.replace("/");
  });

  return (
    <div className="login">
      <div className="login-art">
        <span className="brand">Tape-Truth</span>
        <div style={{ display: "grid", gap: 14 }}>
          <h1>Is the tape still bright enough?</h1>
          <p>Every inspection measured on a phone, signed on the spot, and kept here as evidence.</p>
        </div>
      </div>

      {sent ? (
        <form className="login-form" onSubmit={verify}>
          <h2>Enter the code</h2>
          <p className="muted" style={{ margin: 0 }}>We sent a 6-digit code to {phone}.</p>
          {devCode && <div className="dev-code">Test server, no SMS sent. Your code is <b>{devCode}</b></div>}
          <label className="field">Code
            <input value={code} inputMode="numeric" autoComplete="one-time-code" autoFocus
              onChange={(e) => setCode(e.target.value.replace(/\D/g, "").slice(0, 6))} />
          </label>
          <button className="btn" disabled={busy || code.length !== 6}>{busy ? "Checking…" : "Sign in"}</button>
          <button type="button" className="btn ghost" onClick={() => { setSent(false); setCode(""); setErr(null); }}>Use a different number</button>
          {err && <p className="error" role="alert">{err}</p>}
        </form>
      ) : (
        <form className="login-form" onSubmit={send}>
          <h2>Sign in</h2>
          <p className="muted" style={{ margin: 0 }}>For supervisors and fleet owners. Use the phone number your organisation registered.</p>
          <label className="field">Phone number
            <input value={phone} type="tel" autoComplete="tel" autoFocus onChange={(e) => setPhone(e.target.value)} />
          </label>
          <button className="btn" disabled={busy || phone.length < 10}>{busy ? "Sending…" : "Send code"}</button>
          {err && <p className="error" role="alert">{err}</p>}
        </form>
      )}
    </div>
  );
}

"use client";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useState, type ReactNode } from "react";
import { session, type User } from "@/lib/api";

const ROLE: Record<string, string> = { admin: "Admin", supervisor: "Supervisor", fleet_owner: "Fleet owner", inspector: "Inspector" };

/** Top bar + auth guard for every signed-in page. */
export default function Shell({ children }: { children: ReactNode }) {
  const router = useRouter();
  const [user, setUser] = useState<User | null>(null);
  useEffect(() => {
    if (!session.token) router.replace("/login");
    else setUser(session.user);
  }, [router]);
  if (!user) return null;
  return (
    <>
      <header className="topbar">
        <div className="topbar-in">
          <Link href="/" className="brand">Tape-Truth</Link>
          <div className="who">
            {user.name || "Signed in"}
            <small>{ROLE[user.role] ?? user.role}</small>
          </div>
          <button className="btn ghost" onClick={() => { session.clear(); router.replace("/login"); }}>Sign out</button>
        </div>
      </header>
      <main>{children}</main>
    </>
  );
}

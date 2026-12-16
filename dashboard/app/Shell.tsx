"use client";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useState, type ReactNode } from "react";
import { session, type User } from "@/lib/api";

/** Header + auth guard for every signed-in page. */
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
      <header>
        <Link href="/" className="brand" style={{ color: "inherit", textDecoration: "none" }}>Tape-Truth</Link>
        <span className="muted">{user.role === "fleet_owner" ? "Your vehicles" : user.role}</span>
        <span className="spacer" />
        <span className="muted">{user.name}</span>
        <button className="secondary" onClick={() => { session.clear(); router.replace("/login"); }}>Sign out</button>
      </header>
      <main>{children}</main>
    </>
  );
}

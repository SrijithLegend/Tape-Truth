import "./globals.css";
import "leaflet/dist/leaflet.css";
import type { ReactNode } from "react";
import { Overpass } from "next/font/google";

// Overpass descends from Highway Gothic, the US road-sign face: fits a tool about road safety tape.
const overpass = Overpass({ subsets: ["latin"], weight: ["400", "600", "700", "800"], variable: "--font-overpass" });

export const metadata = { title: "Tape-Truth", description: "Reflective tape inspection records" };

export default function RootLayout({ children }: { children: ReactNode }) {
  return (
    <html lang="en" className={overpass.variable}>
      <body>{children}</body>
    </html>
  );
}

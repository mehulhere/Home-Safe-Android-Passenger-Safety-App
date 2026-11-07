import type { Metadata } from "next";
import "./globals.css";

export const metadata: Metadata = {
  title: "RouteGuard Server",
  description: "RouteGuard safety API and evidence service",
};

export default function RootLayout({ children }: Readonly<{ children: React.ReactNode }>) {
  return (
    <html lang="en">
      <body>{children}</body>
    </html>
  );
}


import { NextResponse } from "next/server";
import { sql } from "@/src/lib/db";

export const runtime = "nodejs";

export async function GET() {
  try {
    await sql`select 1`;
    return NextResponse.json({ status: "ok", database: "ok", time: new Date().toISOString() });
  } catch {
    return NextResponse.json({ status: "degraded", database: "unavailable", time: new Date().toISOString() }, { status: 503 });
  }
}

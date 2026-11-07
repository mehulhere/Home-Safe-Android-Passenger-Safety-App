import { NextResponse } from "next/server";
import { sql } from "@/src/lib/db";

export const runtime = "nodejs";

export async function healthResponse(checkDatabase: () => Promise<unknown>) {
  try {
    await checkDatabase();
    return NextResponse.json({ status: "ok", database: "ok", time: new Date().toISOString() });
  } catch {
    return NextResponse.json({ status: "degraded", database: "unavailable", time: new Date().toISOString() }, { status: 503 });
  }
}

export async function GET() {
  return healthResponse(async () => sql`select 1`);
}

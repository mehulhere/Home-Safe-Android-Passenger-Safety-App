import { NextResponse } from "next/server";
import { z } from "zod";
import { sql } from "@/src/lib/db";
import { handleRouteError, jsonError, readJson } from "@/src/lib/http";
import { createDeviceToken, hashDeviceToken } from "@/src/lib/security";
import { enforceRateLimit, requestIp } from "@/src/lib/rate-limit";

export const runtime = "nodejs";

const bodySchema = z.object({
  installationId: z.string().uuid(),
  displayName: z.string().trim().min(1).max(80).optional(),
  registrationToken: z.string().regex(/^[A-Za-z0-9_-]{43}$/).optional(),
});

export async function POST(request: Request) {
  try {
    enforceRateLimit("register:" + requestIp(request), 10, 60 * 60 * 1000);
    const body = bodySchema.parse(await readJson(request));
    const token = body.registrationToken ?? createDeviceToken();
    const tokenHash = hashDeviceToken(token);
    const rows = await sql<{ id: string }[]>`
      insert into devices (installation_id, token_hash, display_name)
      values (${body.installationId}, ${tokenHash}, ${body.displayName ?? null})
      on conflict (installation_id) do update
      set display_name = coalesce(excluded.display_name, devices.display_name),
          updated_at = now()
      where devices.token_hash = excluded.token_hash and devices.revoked_at is null
      returning id
    `;
    if (!rows[0]) return jsonError("Installation is already registered", 409);
    return NextResponse.json({ deviceId: rows[0].id, token }, { status: 201 });
  } catch (error) {
    return handleRouteError(error);
  }
}

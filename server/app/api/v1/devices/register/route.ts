import { NextResponse } from "next/server";
import { z } from "zod";
import { sql } from "@/src/lib/db";
import { handleRouteError } from "@/src/lib/http";
import { createDeviceToken, hashDeviceToken } from "@/src/lib/security";
import { enforceRateLimit, requestIp } from "@/src/lib/rate-limit";

export const runtime = "nodejs";

const bodySchema = z.object({
  installationId: z.string().uuid(),
  displayName: z.string().trim().min(1).max(80).optional(),
});

export async function POST(request: Request) {
  try {
    enforceRateLimit("register:" + requestIp(request), 10, 60 * 60 * 1000);
    const body = bodySchema.parse(await request.json());
    const token = createDeviceToken();
    const tokenHash = hashDeviceToken(token);
    const rows = await sql<{ id: string }[]>`
      insert into devices (installation_id, token_hash, display_name)
      values (${body.installationId}, ${tokenHash}, ${body.displayName ?? null})
      on conflict (installation_id) do update
      set token_hash = excluded.token_hash,
          display_name = coalesce(excluded.display_name, devices.display_name),
          revoked_at = null,
          updated_at = now()
      returning id
    `;
    return NextResponse.json({ deviceId: rows[0].id, token }, { status: 201 });
  } catch (error) {
    return handleRouteError(error);
  }
}

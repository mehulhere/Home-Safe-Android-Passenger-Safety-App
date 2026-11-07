import type { NextRequest } from "next/server";
import { sql } from "./db";
import { AuthError } from "./http";
import { hashDeviceToken } from "./security";

export type AuthenticatedDevice = {
  id: string;
  installationId: string;
};

export async function requireDevice(request: NextRequest): Promise<AuthenticatedDevice> {
  const header = request.headers.get("authorization");
  if (!header?.startsWith("Bearer ")) throw new AuthError("Missing device token");
  const tokenHash = hashDeviceToken(header.slice(7));
  const rows = await sql<{ id: string; installation_id: string }[]>`
    select id, installation_id
    from devices
    where token_hash = ${tokenHash} and revoked_at is null
    limit 1
  `;
  if (!rows[0]) throw new AuthError("Invalid device token");
  return { id: rows[0].id, installationId: rows[0].installation_id };
}


import { z } from "zod";
import type { NextRequest } from "next/server";
import { NextResponse } from "next/server";
import { requireDevice } from "@/src/lib/auth";
import { sql } from "@/src/lib/db";
import { handleRouteError, AuthError } from "@/src/lib/http";
import { deleteEvidenceObject } from "@/src/lib/storage";

export const runtime = "nodejs";

export async function DELETE(request: NextRequest, context: { params: Promise<{ evidenceId: string }> }) {
  try {
    const device = await requireDevice(request);
    const { evidenceId } = await context.params;
    z.string().uuid().parse(evidenceId);
    const rows = await sql<{ object_key: string }[]>`
      select evidence.object_key
      from evidence
      join trips on trips.id = evidence.trip_id
      where evidence.id = ${evidenceId} and trips.device_id = ${device.id}
      limit 1
    `;
    if (!rows[0]) throw new AuthError("Evidence not found", 404);
    await deleteEvidenceObject(rows[0].object_key);
    await sql`delete from evidence where id = ${evidenceId}`;
    return NextResponse.json({ deleted: true });
  } catch (error) {
    return handleRouteError(error);
  }
}


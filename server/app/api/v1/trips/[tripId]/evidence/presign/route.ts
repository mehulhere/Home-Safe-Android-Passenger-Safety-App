import type { NextRequest } from "next/server";
import { NextResponse } from "next/server";
import { randomUUID } from "node:crypto";
import { z } from "zod";
import { requireDevice } from "@/src/lib/auth";
import { sql } from "@/src/lib/db";
import { handleRouteError, jsonError, readJson } from "@/src/lib/http";
import { createEvidenceUploadUrl } from "@/src/lib/storage";
import { requireOwnedTrip } from "@/src/lib/trips";
import { enforceRateLimit } from "@/src/lib/rate-limit";

export const runtime = "nodejs";

const schema = z.object({
  clientEvidenceId: z.string().uuid(),
  capturedAt: z.string().datetime(),
  contentType: z.enum(["image/jpeg", "image/webp"]),
  byteSize: z.number().int().positive().max(5_000_000),
  personConfidence: z.number().min(0).max(1),
  latitude: z.number().min(-90).max(90),
  longitude: z.number().min(-180).max(180),
});

export async function POST(request: NextRequest, context: { params: Promise<{ tripId: string }> }) {
  try {
    const device = await requireDevice(request);
    enforceRateLimit("evidence:" + device.id, 120, 60 * 1000);
    const { tripId } = await context.params;
    await requireOwnedTrip(tripId, device.id);
    const body = schema.parse(await readJson(request));
    const evidenceId = randomUUID();
    const extension = body.contentType === "image/webp" ? "webp" : "jpg";
    const objectKey = `trips/${tripId}/${evidenceId}.${extension}`;
    const rows = await sql<{ id: string; object_key: string }[]>`
      insert into evidence (
        id, trip_id, client_evidence_id, object_key, content_type, byte_size,
        person_confidence, captured_at, latitude, longitude
      ) values (
        ${evidenceId}, ${tripId}, ${body.clientEvidenceId}, ${objectKey}, ${body.contentType},
        ${body.byteSize}, ${body.personConfidence}, ${body.capturedAt}, ${body.latitude}, ${body.longitude}
      )
      on conflict (trip_id, client_evidence_id) do update set updated_at = now()
      where evidence.content_type = excluded.content_type and evidence.byte_size = excluded.byte_size
      returning id, object_key
    `;
    if (!rows[0]) return jsonError("Evidence upload parameters changed", 409);
    const uploadUrl = await createEvidenceUploadUrl(rows[0].object_key, body.contentType, body.byteSize);
    return NextResponse.json({ evidenceId: rows[0].id, uploadUrl, objectKey: rows[0].object_key }, { status: 201 });
  } catch (error) {
    return handleRouteError(error);
  }
}

import type { NextRequest } from "next/server";
import { NextResponse } from "next/server";
import { z } from "zod";
import { requireDevice } from "@/src/lib/auth";
import { sql } from "@/src/lib/db";
import { env } from "@/src/lib/env";
import { handleRouteError, readJson } from "@/src/lib/http";
import { earlyWarningMessage, emergencyMessage } from "@/src/lib/messages";
import { requireOwnedTrip } from "@/src/lib/trips";
import { enforceRateLimit } from "@/src/lib/rate-limit";

export const runtime = "nodejs";

const schema = z.object({
  stage: z.enum(["early_warning", "emergency"]),
  idempotencyKey: z.string().min(8).max(160),
  latitude: z.number().min(-90).max(90).optional(),
  longitude: z.number().min(-180).max(180).optional(),
  localTime: z.string().min(1).max(80),
  manual: z.boolean().default(false),
}).refine(({ stage, manual, latitude, longitude }) => {
  if (manual && stage !== "emergency") return false;
  return (latitude !== undefined && longitude !== undefined) ||
    (manual && latitude === undefined && longitude === undefined);
}, {
  message: "Provide both coordinates, or omit both for a manual emergency alert",
});

export async function POST(request: NextRequest, context: { params: Promise<{ tripId: string }> }) {
  try {
    const device = await requireDevice(request);
    enforceRateLimit("alerts:" + device.id, 12, 60 * 60 * 1000);
    const { tripId } = await context.params;
    const trip = await requireOwnedTrip(tripId, device.id);
    const body = schema.parse(await readJson(request));
    const mapLink = body.latitude === undefined ? undefined : `https://maps.google.com/?q=${body.latitude},${body.longitude}`;
    const trackingLink = `${env.APP_BASE_URL.replace(/\/$/, "")}/e/${trip.share_token}`;
    const message = body.stage === "early_warning"
      ? earlyWarningMessage({ passengerName: trip.passenger_name, mapLink, destination: trip.destination_label, localTime: body.localTime })
      : emergencyMessage({ passengerName: trip.passenger_name, mapLink, destination: trip.destination_label, localTime: body.localTime, trackingLink, manual: body.manual });
    const result = await sql`
      insert into alert_jobs (trip_id, stage, idempotency_key, message_body)
      values (${tripId}, ${body.stage}, ${body.idempotencyKey}, ${message})
      on conflict (trip_id, idempotency_key) do nothing
      returning id
    `;
    return NextResponse.json({ accepted: true, duplicate: result.length === 0 }, { status: 202 });
  } catch (error) {
    return handleRouteError(error);
  }
}

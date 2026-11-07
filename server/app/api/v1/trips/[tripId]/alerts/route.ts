import type { NextRequest } from "next/server";
import { NextResponse } from "next/server";
import { z } from "zod";
import { requireDevice } from "@/src/lib/auth";
import { sql } from "@/src/lib/db";
import { env } from "@/src/lib/env";
import { handleRouteError } from "@/src/lib/http";
import { earlyWarningMessage, emergencyMessage } from "@/src/lib/messages";
import { requireOwnedTrip } from "@/src/lib/trips";
import { enforceRateLimit } from "@/src/lib/rate-limit";

export const runtime = "nodejs";

const schema = z.object({
  stage: z.enum(["early_warning", "emergency"]),
  idempotencyKey: z.string().min(8).max(160),
  latitude: z.number().min(-90).max(90),
  longitude: z.number().min(-180).max(180),
  localTime: z.string().min(1).max(80),
});

export async function POST(request: NextRequest, context: { params: Promise<{ tripId: string }> }) {
  try {
    const device = await requireDevice(request);
    enforceRateLimit("alerts:" + device.id, 12, 60 * 60 * 1000);
    const { tripId } = await context.params;
    const trip = await requireOwnedTrip(tripId, device.id);
    const body = schema.parse(await request.json());
    const mapLink = `https://maps.google.com/?q=${body.latitude},${body.longitude}`;
    const trackingLink = `${env.APP_BASE_URL}/e/${trip.share_token}`;
    const message = body.stage === "early_warning"
      ? earlyWarningMessage({ passengerName: trip.passenger_name, mapLink, destination: trip.destination_label, localTime: body.localTime })
      : emergencyMessage({ passengerName: trip.passenger_name, mapLink, destination: trip.destination_label, localTime: body.localTime, trackingLink });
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

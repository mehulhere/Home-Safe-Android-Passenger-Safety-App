import type { NextRequest } from "next/server";
import { NextResponse } from "next/server";
import { z } from "zod";
import { requireDevice } from "@/src/lib/auth";
import { sql } from "@/src/lib/db";
import { env } from "@/src/lib/env";
import { AuthError, handleRouteError, jsonError, readJson } from "@/src/lib/http";
import { earlyWarningMessage, emergencyMessage } from "@/src/lib/messages";
import { requireOwnedTrip } from "@/src/lib/trips";
import { enforceRateLimit } from "@/src/lib/rate-limit";

export const runtime = "nodejs";

const schema = z.object({
  stage: z.enum(["early_warning", "emergency"]),
  idempotencyKey: z.string().min(8).max(160),
  latitude: z.number().min(-90).max(90).optional(),
  longitude: z.number().min(-180).max(180).optional(),
  locationAt: z.string().datetime().optional(),
  localTime: z.string().min(1).max(80),
  manual: z.boolean().default(false),
}).refine(({ stage, manual, latitude, longitude }) => {
  if (manual && stage !== "emergency") return false;
  return (latitude !== undefined && longitude !== undefined) ||
    (manual && latitude === undefined && longitude === undefined);
}, {
  message: "Provide both coordinates, or omit both for a manual emergency alert",
});

export async function GET(request: NextRequest, context: { params: Promise<{ tripId: string }> }) {
  try {
    const device = await requireDevice(request);
    const { tripId } = await context.params;
    z.string().uuid().parse(tripId);
    const key = schema.shape.idempotencyKey.parse(request.nextUrl.searchParams.get("idempotencyKey"));
    const [trip] = await sql<{ status: string | null }[]>`
      select (
        select j.status from alert_jobs j
        where j.trip_id = t.id and j.idempotency_key = ${key}
      ) as status
      from trips t
      where t.id = ${tripId} and t.device_id = ${device.id}
    `;
    if (!trip) throw new AuthError("Trip not found", 404);
    if (trip.status === null) throw new AuthError("Alert not found", 404);
    return NextResponse.json({ status: trip.status }, { headers: { "Cache-Control": "no-store" } });
  } catch (error) {
    return handleRouteError(error);
  }
}

export async function POST(request: NextRequest, context: { params: Promise<{ tripId: string }> }) {
  try {
    const device = await requireDevice(request);
    const { tripId } = await context.params;
    const trip = await requireOwnedTrip(tripId, device.id);
    if (env.SMS_PROVIDER === "disabled") return jsonError("Contact alerts are unavailable", 501);
    const body = schema.parse(await readJson(request));
    // A delayed phone request may carry a fix older than the last heartbeat.
    const cutoff = Date.now() + 120_000;
    const measured = body.locationAt && Date.parse(body.locationAt) <= cutoff ? body.locationAt : null;
    const previous = trip.latest_location_at?.getTime();
    const useSaved = trip.latest_latitude != null && trip.latest_longitude != null &&
      (body.latitude === undefined || !measured || (previous != null && previous <= cutoff && previous >= Date.parse(measured)));
    const latitude = useSaved ? trip.latest_latitude : body.latitude;
    const longitude = useSaved ? trip.latest_longitude : body.longitude;
    const mapLink = latitude == null ? undefined : `https://maps.google.com/?q=${latitude},${longitude}`;
    const trackingLink = `${env.APP_BASE_URL.replace(/\/$/, "")}/e/${trip.share_token}`;
    const message = body.stage === "early_warning"
      ? earlyWarningMessage({ passengerName: trip.passenger_name, mapLink, destination: trip.destination_label, localTime: body.localTime })
      : emergencyMessage({ passengerName: trip.passenger_name, mapLink, destination: trip.destination_label, localTime: body.localTime, trackingLink, manual: body.manual });
    const duplicate = await sql.begin(async (tx) => {
      const [recipient] = await tx`
        select 1 from trip_contacts where trip_id = ${tripId}
        and case when ${body.stage} = 'emergency' then receives_emergency_alert else receives_early_warning end
        limit 1
      `;
      if (!recipient) throw new AuthError("No eligible contacts for this alert", 422);
      const jobs = await tx`
        insert into alert_jobs (trip_id, stage, idempotency_key, message_body)
        values (${tripId}, ${body.stage}, ${body.idempotencyKey}, ${message})
        on conflict (trip_id, idempotency_key) do update
        set status = 'pending', attempts = 0, last_error = null, available_at = now(),
            locked_at = null, sent_at = null, message_body = excluded.message_body
        where alert_jobs.status = 'failed' and alert_jobs.stage = excluded.stage
        returning id
      `;
      // An exception rolls back a new job. Retries keep their delivery receipts.
      if (jobs.length) {
        enforceRateLimit(`alerts:${device.id}:${body.stage}`, 12, 60 * 60 * 1000);
      } else {
        const [existing] = await tx`
          select stage from alert_jobs where trip_id = ${tripId} and idempotency_key = ${body.idempotencyKey}
        `;
        if (existing?.stage !== body.stage) throw new AuthError("Alert key belongs to a different stage", 409);
      }
      if (body.latitude !== undefined && body.longitude !== undefined) {
        await tx`
          update trips set latest_latitude = ${body.latitude}, latest_longitude = ${body.longitude},
            latest_location_at = ${measured}, latest_speed_metres_per_second = null, updated_at = now()
          where id = ${tripId} and (latest_latitude is null or
            (${measured}::timestamptz is not null and (latest_location_at is null or latest_location_at > now() + interval '2 minutes' or latest_location_at < ${measured}::timestamptz)))
        `;
      }
      return jobs.length === 0;
    });
    return NextResponse.json({ accepted: true, duplicate }, { status: 202 });
  } catch (error) {
    return handleRouteError(error);
  }
}

import type { NextRequest } from "next/server";
import { NextResponse } from "next/server";
import { z } from "zod";
import { requireDevice } from "@/src/lib/auth";
import { sql } from "@/src/lib/db";
import { handleRouteError } from "@/src/lib/http";
import { requireOwnedTrip } from "@/src/lib/trips";
import { enforceRateLimit } from "@/src/lib/rate-limit";

export const runtime = "nodejs";

const schema = z.object({
  clientEventId: z.string().uuid(),
  type: z.string().min(1).max(60),
  occurredAt: z.string().datetime(),
  latitude: z.number().min(-90).max(90),
  longitude: z.number().min(-180).max(180),
  accuracyMetres: z.number().nonnegative(),
  speedMetresPerSecond: z.number().nonnegative().nullable(),
  batteryPercent: z.number().min(0).max(100).nullable(),
  metadata: z.record(z.string(), z.string()).default({}),
});

export async function POST(request: NextRequest, context: { params: Promise<{ tripId: string }> }) {
  try {
    const device = await requireDevice(request);
    enforceRateLimit("events:" + device.id, 300, 60 * 1000);
    const { tripId } = await context.params;
    await requireOwnedTrip(tripId, device.id);
    const body = schema.parse(await request.json());
    await sql`
      insert into safety_events (
        trip_id, client_event_id, type, occurred_at, latitude, longitude,
        accuracy_metres, speed_metres_per_second, battery_percent, metadata
      ) values (
        ${tripId}, ${body.clientEventId}, ${body.type}, ${body.occurredAt},
        ${body.latitude}, ${body.longitude}, ${body.accuracyMetres},
        ${body.speedMetresPerSecond}, ${body.batteryPercent}, ${sql.json(body.metadata)}
      )
      on conflict (trip_id, client_event_id) do nothing
    `;
    await sql`
      update trips
      set latest_latitude = ${body.latitude}, latest_longitude = ${body.longitude},
          latest_speed_metres_per_second = ${body.speedMetresPerSecond}, updated_at = now()
      where id = ${tripId}
    `;
    return NextResponse.json({ accepted: true }, { status: 202 });
  } catch (error) {
    return handleRouteError(error);
  }
}

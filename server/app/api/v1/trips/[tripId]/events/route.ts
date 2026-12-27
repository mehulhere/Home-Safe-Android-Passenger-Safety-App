import type { NextRequest } from "next/server";
import { NextResponse } from "next/server";
import { z } from "zod";
import { requireDevice } from "@/src/lib/auth";
import { sql } from "@/src/lib/db";
import { handleRouteError, readJson } from "@/src/lib/http";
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
  speedMetresPerSecond: z.number().nonnegative().nullable().default(null),
  batteryPercent: z.number().min(0).max(100).nullable().default(null),
  metadata: z.record(z.string(), z.string()).default({}),
});

export async function POST(request: NextRequest, context: { params: Promise<{ tripId: string }> }) {
  try {
    const device = await requireDevice(request);
    enforceRateLimit("events:" + device.id, 300, 60 * 1000);
    const { tripId } = await context.params;
    await requireOwnedTrip(tripId, device.id);
    const body = schema.parse(await readJson(request));
    await sql`
      with inserted as (
        insert into safety_events (
          trip_id, client_event_id, type, occurred_at, latitude, longitude,
          accuracy_metres, speed_metres_per_second, battery_percent, metadata
        ) values (
          ${tripId}, ${body.clientEventId}, ${body.type}, ${body.occurredAt},
          ${body.latitude}, ${body.longitude}, ${body.accuracyMetres},
          ${body.speedMetresPerSecond}, ${body.batteryPercent}, ${sql.json(body.metadata)}
        )
        on conflict (trip_id, client_event_id) do nothing
        returning trip_id, latitude, longitude, speed_metres_per_second, occurred_at
      )
      update trips
      set latest_latitude = inserted.latitude, latest_longitude = inserted.longitude,
          latest_speed_metres_per_second = inserted.speed_metres_per_second,
          latest_location_at = case when inserted.occurred_at <= now() + interval '2 minutes' then inserted.occurred_at end,
          updated_at = now()
      from inserted
      where trips.id = inserted.trip_id
        and (trips.latest_latitude is null or
          (inserted.occurred_at <= now() + interval '2 minutes' and
            (trips.latest_location_at is null or trips.latest_location_at > now() + interval '2 minutes'
              or trips.latest_location_at < inserted.occurred_at)))
    `;
    return NextResponse.json({ accepted: true }, { status: 202 });
  } catch (error) {
    return handleRouteError(error);
  }
}

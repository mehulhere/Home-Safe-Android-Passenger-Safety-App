import { z } from "zod";
import { sql } from "./db";
import { AuthError } from "./http";

export async function requireOwnedTrip(tripId: string, deviceId: string) {
  z.string().uuid().parse(tripId);
  const rows = await sql<{ id: string; share_token: string; passenger_name: string; destination_label: string; latest_latitude: number | null; latest_longitude: number | null; latest_location_at: Date | null }[]>`
    select id, share_token, passenger_name, destination_label, latest_latitude, latest_longitude, latest_location_at
    from trips
    where id = ${tripId} and device_id = ${deviceId}
    limit 1
  `;
  if (!rows[0]) throw new AuthError("Trip not found", 404);
  return rows[0];
}


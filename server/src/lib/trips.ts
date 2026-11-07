import { sql } from "./db";
import { AuthError } from "./http";

export async function requireOwnedTrip(tripId: string, deviceId: string) {
  const rows = await sql<{ id: string; share_token: string; passenger_name: string; destination_label: string }[]>`
    select id, share_token, passenger_name, destination_label
    from trips
    where id = ${tripId} and device_id = ${deviceId}
    limit 1
  `;
  if (!rows[0]) throw new AuthError("Trip not found", 404);
  return rows[0];
}


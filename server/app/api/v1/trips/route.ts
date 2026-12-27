import type { NextRequest } from "next/server";
import { NextResponse } from "next/server";
import { z } from "zod";
import { requireDevice } from "@/src/lib/auth";
import { sql } from "@/src/lib/db";
import { AuthError, handleRouteError, readJson } from "@/src/lib/http";
import { createShareToken } from "@/src/lib/security";
import { enforceRateLimit } from "@/src/lib/rate-limit";

export const runtime = "nodejs";

const contact = z.object({
  displayName: z.string().min(1).max(80),
  phoneNumberE164: z.string().regex(/^\+[1-9]\d{7,14}$/),
  receivesEarlyWarning: z.boolean().default(true),
  receivesEmergencyAlert: z.boolean().default(true),
});
const coordinate = z.object({
  latitude: z.number().min(-90).max(90),
  longitude: z.number().min(-180).max(180),
});
const schema = z.object({
  clientTripId: z.string().uuid(),
  passengerName: z.string().min(1).max(80),
  destinationLabel: z.string().min(1).max(240),
  destination: coordinate,
  encodedPolyline: z.string().min(2),
  countryCode: z.enum(["IN", "US"]),
  emergencyNumber: z.enum(["112", "911"]),
  contacts: z.array(contact).min(1).max(10),
}).superRefine((value, context) => {
  // Contact upserts keep the final preference for each phone number.
  const recipients = new Map(value.contacts.map(item => [item.phoneNumberE164, item.receivesEmergencyAlert]));
  if (![...recipients.values()].some(Boolean)) {
    context.addIssue({ code: "custom", path: ["contacts"], message: "Select an emergency contact" });
  }
  const expectedNumber = value.countryCode === "IN" ? "112" : "911";
  if (value.emergencyNumber !== expectedNumber) {
    context.addIssue({
      code: "custom",
      path: ["emergencyNumber"],
      message: `${value.countryCode} requires emergency number ${expectedNumber}`,
    });
  }
});

export async function POST(request: NextRequest) {
  try {
    const device = await requireDevice(request);
    const body = schema.parse(await readJson(request));
    const shareToken = createShareToken();
    const trip = await sql.begin(async (transaction) => {
      const rows = await transaction<{ id: string; share_token: string }[]>`
        insert into trips (
          device_id, client_trip_id, passenger_name, destination_label,
          destination_latitude, destination_longitude, encoded_polyline,
          country_code, emergency_number, share_token
        ) values (
          ${device.id}, ${body.clientTripId}, ${body.passengerName}, ${body.destinationLabel},
          ${body.destination.latitude}, ${body.destination.longitude}, ${body.encodedPolyline},
          ${body.countryCode}, ${body.emergencyNumber}, ${shareToken}
        )
        on conflict (device_id, client_trip_id) do nothing
        returning id, share_token
      `;
      if (rows.length === 0) {
        // Compare the final preferences per phone, independent of input order.
        const recipients = Object.fromEntries(body.contacts.map(item => [
          item.phoneNumberE164, [item.receivesEarlyWarning, item.receivesEmergencyAlert],
        ]));
        const [existing] = await transaction<{ id: string; share_token: string }[]>`
          select t.id, t.share_token from trips t
          where device_id = ${device.id} and client_trip_id = ${body.clientTripId}
            and passenger_name = ${body.passengerName} and destination_label = ${body.destinationLabel}
            and destination_latitude = ${body.destination.latitude} and destination_longitude = ${body.destination.longitude}
            and encoded_polyline = ${body.encodedPolyline} and country_code = ${body.countryCode}
            and emergency_number = ${body.emergencyNumber}
            and (select jsonb_object_agg(c.phone_number_e164, jsonb_build_array(tc.receives_early_warning, tc.receives_emergency_alert))
                 from trip_contacts tc join contacts c on c.id = tc.contact_id where tc.trip_id = t.id)
                = ${JSON.stringify(recipients)}::text::jsonb
        `;
        if (!existing) throw new AuthError("This trip ID is already registered with different details", 409);
        return existing;
      }
      for (const item of body.contacts) {
        const contacts = await transaction<{ id: string }[]>`
          insert into contacts (device_id, display_name, phone_number_e164)
          values (${device.id}, ${item.displayName}, ${item.phoneNumberE164})
          on conflict (device_id, phone_number_e164) do update
          set display_name = excluded.display_name, updated_at = now()
          returning id
        `;
        await transaction`
          insert into trip_contacts (trip_id, contact_id, receives_early_warning, receives_emergency_alert)
          values (${rows[0].id}, ${contacts[0].id}, ${item.receivesEarlyWarning}, ${item.receivesEmergencyAlert})
          on conflict (trip_id, contact_id) do update
          set receives_early_warning = excluded.receives_early_warning,
              receives_emergency_alert = excluded.receives_emergency_alert
        `;
      }
      enforceRateLimit("trips:" + device.id, 30, 24 * 60 * 60 * 1000);
      return rows[0];
    });
    return NextResponse.json({ tripId: trip.id, shareToken: trip.share_token }, { status: 201 });
  } catch (error) {
    return handleRouteError(error);
  }
}

import type { NextRequest } from "next/server";
import { NextResponse } from "next/server";
import { z } from "zod";
import { requireDevice } from "@/src/lib/auth";
import { env } from "@/src/lib/env";
import { handleRouteError, jsonError, readJson } from "@/src/lib/http";
import { enforceRateLimit } from "@/src/lib/rate-limit";

export const runtime = "nodejs";

const coordinate = z.object({ latitude: z.number().min(-90).max(90), longitude: z.number().min(-180).max(180) });
const schema = z.object({
  origin: coordinate,
  destination: coordinate,
  intermediates: z.array(coordinate).max(10).default([]),
});

function waypoint(value: z.infer<typeof coordinate>, via = false) {
  return { location: { latLng: value }, via };
}

export async function POST(request: NextRequest) {
  try {
    const device = await requireDevice(request);
    enforceRateLimit("routes:" + device.id, 60, 60 * 1000);
    const body = schema.parse(await readJson(request));
    if (!env.GOOGLE_MAPS_SERVER_API_KEY) return jsonError("Google Maps server key is not configured", 503);

    const response = await fetch("https://routes.googleapis.com/directions/v2:computeRoutes", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "X-Goog-Api-Key": env.GOOGLE_MAPS_SERVER_API_KEY,
        "X-Goog-FieldMask": "routes.routeLabels,routes.distanceMeters,routes.duration,routes.description,routes.polyline.encodedPolyline,routes.viewport",
      },
      body: JSON.stringify({
        origin: waypoint(body.origin),
        destination: waypoint(body.destination),
        intermediates: body.intermediates.map((value) => waypoint(value, true)),
        travelMode: "DRIVE",
        routingPreference: "TRAFFIC_AWARE",
        computeAlternativeRoutes: body.intermediates.length === 0,
        polylineQuality: "HIGH_QUALITY",
        polylineEncoding: "ENCODED_POLYLINE",
      }),
      cache: "no-store",
    });
    if (!response.ok) return jsonError("Routes request failed", 502, await response.text());
    return NextResponse.json(await response.json());
  } catch (error) {
    return handleRouteError(error);
  }
}

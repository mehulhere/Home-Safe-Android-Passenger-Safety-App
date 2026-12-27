import type { NextRequest } from "next/server";
import { z } from "zod";
import { requireDevice } from "@/src/lib/auth";
import { requestGoogleMaps } from "@/src/lib/google-maps";
import { env } from "@/src/lib/env";
import { localRoutes } from "@/src/lib/local-maps";
import { handleRouteError, readJson } from "@/src/lib/http";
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
    if (env.OSRM_URL) return await localRoutes(env.OSRM_URL, body);
    return await requestGoogleMaps("Routes", {
      origin: waypoint(body.origin),
      destination: waypoint(body.destination),
      intermediates: body.intermediates.map((value) => waypoint(value, true)),
      travelMode: "DRIVE",
      routingPreference: "TRAFFIC_AWARE",
      computeAlternativeRoutes: body.intermediates.length === 0,
      polylineQuality: "HIGH_QUALITY",
      polylineEncoding: "ENCODED_POLYLINE",
    });
  } catch (error) {
    return handleRouteError(error);
  }
}

import type { NextRequest } from "next/server";
import { NextResponse } from "next/server";
import { env } from "@/src/lib/env";
import { handleRouteError, jsonError } from "@/src/lib/http";
import { requireDevice } from "@/src/lib/auth";
import { enforceRateLimit } from "@/src/lib/rate-limit";

export const runtime = "nodejs";

export async function GET(request: NextRequest) {
  try {
    const device = await requireDevice(request);
    enforceRateLimit("places:" + device.id, 60, 60 * 1000);
    const query = request.nextUrl.searchParams.get("q")?.trim();
    if (!query || query.length < 2) return jsonError("Query must contain at least two characters", 400);
    if (!env.GOOGLE_MAPS_SERVER_API_KEY) return jsonError("Google Maps server key is not configured", 503);

    const response = await fetch("https://places.googleapis.com/v1/places:searchText", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "X-Goog-Api-Key": env.GOOGLE_MAPS_SERVER_API_KEY,
        "X-Goog-FieldMask": "places.id,places.displayName,places.formattedAddress,places.location",
      },
      body: JSON.stringify({ textQuery: query, maxResultCount: 8 }),
      cache: "no-store",
    });
    if (!response.ok) return jsonError("Places request failed", 502, await response.text());
    return NextResponse.json(await response.json());
  } catch (error) {
    return handleRouteError(error);
  }
}

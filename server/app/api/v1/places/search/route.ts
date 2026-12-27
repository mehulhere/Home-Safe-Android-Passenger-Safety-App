import type { NextRequest } from "next/server";
import { requestGoogleMaps } from "@/src/lib/google-maps";
import { env } from "@/src/lib/env";
import { localPlaces } from "@/src/lib/local-maps";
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
    if (env.OSRM_URL) return await localPlaces(query);
    return await requestGoogleMaps("Places", { textQuery: query, maxResultCount: 8 });
  } catch (error) {
    return handleRouteError(error);
  }
}

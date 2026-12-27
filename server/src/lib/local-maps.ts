import { NextResponse } from "next/server";
import { z } from "zod";
import { sql } from "./db";
import { jsonError } from "./http";

type Coordinate = { latitude: number; longitude: number };
type RouteRequest = { origin: Coordinate; intermediates: Coordinate[]; destination: Coordinate };

const osrmResult = z.object({
  code: z.literal("Ok"),
  routes: z.array(z.object({
    geometry: z.string().min(1),
    distance: z.number().nonnegative().max(2_147_483_647),
    duration: z.number().nonnegative(),
  })).min(1),
});

export async function localRoutes(base: string, { origin, intermediates, destination }: RouteRequest) {
  const stops = [origin, ...intermediates, destination];
  const coordinates = stops.map(p => `${p.longitude.toFixed(7)},${p.latitude.toFixed(7)}`).join(";");
  // Bound snapping even when the requested point falls outside the loaded extract.
  const radiuses = stops.map((_, index) => index === 0 ? 100 : 200).join(";");
  const options = `overview=full&geometries=polyline&generate_hints=false&alternatives=${!intermediates.length}&radiuses=${radiuses}`;
  const timeout = AbortSignal.timeout(8_000);
  try {
    const response = await fetch(`${base.replace(/\/+$/, "")}/route/v1/driving/${coordinates}?${options}`, {
      cache: "no-store", redirect: "error", signal: timeout,
    });
    const body = await response.json();
    if (response.status === 400 && (body?.code === "NoSegment" || body?.code === "NoRoute")) {
      return NextResponse.json({ routes: [] });
    }
    const result = osrmResult.safeParse(body);
    if (!response.ok || !result.success) return jsonError("Routing service returned an invalid response", 502);
    return NextResponse.json({
      routes: result.data.routes.map((route, index) => ({
        routeLabels: [index === 0 ? "DEFAULT_ROUTE" : "DEFAULT_ROUTE_ALTERNATE"],
        distanceMeters: Math.round(route.distance),
        duration: `${Math.round(route.duration)}s`,
        polyline: { encodedPolyline: route.geometry },
      })),
    });
  } catch {
    // Fetch errors can contain the full URL, including the passenger's coordinates.
    return timeout.aborted ? jsonError("Routing service timed out", 504) : jsonError("Routing service unavailable", 502);
  }
}

type Place = { osm_id: string; display_name: string; context: string; latitude: number; longitude: number };

export async function localPlaces(query: string) {
  if (query.length > 200) return jsonError("Place query is too long", 400);
  // Keep combining marks in Hindi names and exclude LIKE wildcard characters.
  const normalized = query.normalize("NFKC").toLowerCase().replace(/[^\p{L}\p{M}\p{N}]+/gu, " ").trim();
  if (normalized.length < 2) return jsonError("Enter at least two characters of a place name", 400);
  const prefixes = normalized.split(" ").map(word => `% ${word}%`);
  const places = await sql<Place[]>`
    select osm_id, display_name, context, latitude, longitude
    from local_places
    where (' ' || search_text) like all (${sql.array(prefixes)}::text[])
    order by case
      when lower(display_name) = ${normalized} then 0
      when search_text like ${normalized + "%"} then 1
      else 2 end,
      rank desc, length(display_name), osm_id
    limit 8
  `;
  return NextResponse.json({
    places: places.map(place => ({
      id: place.osm_id,
      displayName: { text: place.display_name },
      formattedAddress: place.context,
      location: { latitude: place.latitude, longitude: place.longitude },
    })),
  });
}

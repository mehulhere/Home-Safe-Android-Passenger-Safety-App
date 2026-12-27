import { NextResponse } from "next/server";
import { env } from "./env";
import { jsonError } from "./http";

const services = {
  Places: {
    url: "https://places.googleapis.com/v1/places:searchText",
    fieldMask: "places.id,places.displayName,places.formattedAddress,places.location",
  },
  Routes: {
    url: "https://routes.googleapis.com/directions/v2:computeRoutes",
    fieldMask: "routes.routeLabels,routes.distanceMeters,routes.duration,routes.description,routes.polyline.encodedPolyline,routes.viewport",
  },
};

export async function requestGoogleMaps(service: keyof typeof services, body: object) {
  if (!env.GOOGLE_MAPS_SERVER_API_KEY) return jsonError("Google Maps server key is not configured", 503);
  const { url, fieldMask } = services[service];
  const response = await fetch(url, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "X-Goog-Api-Key": env.GOOGLE_MAPS_SERVER_API_KEY,
      "X-Goog-FieldMask": fieldMask,
    },
    body: JSON.stringify(body),
    cache: "no-store",
  });
  if (!response.ok) return jsonError(`${service} request failed`, 502, await response.text());
  return NextResponse.json(await response.json());
}

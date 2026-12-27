import { NextRequest } from "next/server";
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  auth: vi.fn(),
  enforce: vi.fn(),
  env: { OSRM_URL: "", GOOGLE_MAPS_SERVER_API_KEY: "test-key" },
}));
vi.mock("@/src/lib/auth", () => ({ requireDevice: mocks.auth }));
vi.mock("@/src/lib/rate-limit", () => ({ enforceRateLimit: mocks.enforce }));
vi.mock("@/src/lib/env", () => ({ env: mocks.env }));

import { POST } from "./route";

const validBody = {
  origin: { latitude: 28.6, longitude: 77.2 },
  destination: { latitude: 28.7, longitude: 77.3 },
  intermediates: [{ latitude: 28.65, longitude: 77.25 }],
};

describe("POST /routes", () => {
  beforeEach(() => {
    mocks.auth.mockReset().mockResolvedValue({ id: "device" });
    mocks.enforce.mockReset();
    mocks.env.GOOGLE_MAPS_SERVER_API_KEY = "test-key";
    mocks.env.OSRM_URL = "";
    vi.unstubAllGlobals();
  });

  it("routes via every stop locally without sending the Google key", async () => {
    mocks.env.OSRM_URL = "http://routing.test/";
    const route = { geometry: "abcd", distance: 45.6, duration: 9.1 };
    const fetch = vi.fn().mockResolvedValue(Response.json({ code: "Ok", routes: [route] }));
    vi.stubGlobal("fetch", fetch);
    const response = await POST(request(validBody));
    expect(await response.json()).toEqual({ routes: [{
      routeLabels: ["DEFAULT_ROUTE"], distanceMeters: 46, duration: "9s", polyline: { encodedPolyline: "abcd" },
    }] });
    const [url, options] = fetch.mock.calls[0];
    const parsed = new URL(url);
    expect(parsed.origin).toBe(mocks.env.OSRM_URL.slice(0, -1));
    expect(parsed.pathname).toBe("/route/v1/driving/77.2000000,28.6000000;77.2500000,28.6500000;77.3000000,28.7000000");
    expect(Object.fromEntries(parsed.searchParams)).toEqual({
      radiuses: "100;200;200", overview: "full", geometries: "polyline", alternatives: "false", generate_hints: "false",
    });
    expect(options).toEqual({ cache: "no-store", redirect: "error", signal: expect.any(AbortSignal) });
  });

  it("returns local alternatives only for a direct request", async () => {
    mocks.env.OSRM_URL = "http://routing.test";
    const route = { geometry: "abcd", distance: 10, duration: 4 };
    const fetch = vi.fn().mockResolvedValue(Response.json({ code: "Ok", routes: [route, { ...route, geometry: "efgh" }] }));
    vi.stubGlobal("fetch", fetch);
    const response = await POST(request({ ...validBody, intermediates: [] }));
    expect(new URL(fetch.mock.calls[0][0]).searchParams.get("alternatives")).toBe("true");
    expect((await response.json()).routes[1].polyline.encodedPolyline).toBe("efgh");
  });

  it.each(["NoSegment", "NoRoute"])("returns no routes for OSRM %s without a Google fallback", async code => {
    mocks.env.OSRM_URL = "http://routing.test";
    const fetch = vi.fn().mockResolvedValue(Response.json({ code }, { status: 400 }));
    vi.stubGlobal("fetch", fetch);
    const response = await POST(request(validBody));
    expect(response.status).toBe(200);
    expect(await response.json()).toEqual({ routes: [] });
    expect(fetch).toHaveBeenCalledTimes(1);
  });

  it("does not return malformed local routes or leak upstream errors", async () => {
    mocks.env.OSRM_URL = "http://routing.test";
    vi.stubGlobal("fetch", vi.fn()
      .mockResolvedValueOnce(Response.json({ code: "Ok", routes: [{}] }))
      .mockRejectedValueOnce(new Error("private URL")));
    expect((await POST(request(validBody))).status).toBe(502);
    const response = await POST(request(validBody));
    expect(response.status).toBe(502);
    expect(await response.text()).not.toContain("private URL");
  });

  it("rejects impossible coordinates before calling Google", async () => {
    const fetch = vi.fn();
    vi.stubGlobal("fetch", fetch);
    const response = await POST(request({ ...validBody, origin: { latitude: 91, longitude: 0 } }));
    expect(response.status).toBe(400);
    expect(fetch).not.toHaveBeenCalled();
  });

  it("reports missing Google configuration", async () => {
    mocks.env.GOOGLE_MAPS_SERVER_API_KEY = "";
    expect((await POST(request(validBody))).status).toBe(503);
  });

  it("marks user waypoints as via points and disables alternatives", async () => {
    const fetch = vi.fn().mockResolvedValue(new Response(JSON.stringify({ routes: [{ distanceMeters: 10 }] }), { status: 200 }));
    vi.stubGlobal("fetch", fetch);
    const response = await POST(request(validBody));
    expect(response.status).toBe(200);
    const googleBody = JSON.parse(fetch.mock.calls[0][1].body);
    expect(googleBody.intermediates).toEqual([{ location: { latLng: validBody.intermediates[0] }, via: true }]);
    expect(googleBody.computeAlternativeRoutes).toBe(false);
    expect(mocks.enforce).toHaveBeenCalledWith("routes:device", 60, 60_000);
  });

  it("requests route alternatives when there are no must-pass points", async () => {
    const fetch = vi.fn().mockResolvedValue(new Response(JSON.stringify({ routes: [] }), { status: 200 }));
    vi.stubGlobal("fetch", fetch);
    await POST(request({ ...validBody, intermediates: [] }));
    expect(JSON.parse(fetch.mock.calls[0][1].body).computeAlternativeRoutes).toBe(true);
  });

  it("maps Google route failures to 502", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(new Response("bad route", { status: 400 })));
    const response = await POST(request(validBody));
    expect(response.status).toBe(502);
    expect(await response.json()).toMatchObject({ error: "Routes request failed", details: "bad route" });
  });
});

function request(body: unknown) {
  return new NextRequest("https://test/api/v1/routes", { method: "POST", body: JSON.stringify(body) });
}

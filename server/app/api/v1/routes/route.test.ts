import { NextRequest } from "next/server";
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  auth: vi.fn(),
  enforce: vi.fn(),
  env: { GOOGLE_MAPS_SERVER_API_KEY: "test-key" },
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
    vi.unstubAllGlobals();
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

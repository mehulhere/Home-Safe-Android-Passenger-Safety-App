import { NextRequest } from "next/server";
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  sql: Object.assign(vi.fn(), { array: (values: string[]) => values }),
  auth: vi.fn(),
  enforce: vi.fn(),
  env: { OSRM_URL: "", GOOGLE_MAPS_SERVER_API_KEY: "test-key" },
}));
vi.mock("@/src/lib/db", () => ({ sql: mocks.sql }));
vi.mock("@/src/lib/auth", () => ({ requireDevice: mocks.auth }));
vi.mock("@/src/lib/rate-limit", () => ({ enforceRateLimit: mocks.enforce }));
vi.mock("@/src/lib/env", () => ({ env: mocks.env }));

import { GET } from "./route";

describe("GET /places/search", () => {
  beforeEach(() => {
    mocks.auth.mockReset().mockResolvedValue({ id: "device" });
    mocks.enforce.mockReset();
    mocks.sql.mockReset();
    mocks.env.GOOGLE_MAPS_SERVER_API_KEY = "test-key";
    mocks.env.OSRM_URL = "";
    vi.unstubAllGlobals();
  });

  it("binds Hindi and English word prefixes and maps local rows to Android places", async () => {
    mocks.env.OSRM_URL = "http://routing.test";
    mocks.sql.mockResolvedValue([{
      osm_id: "n1", display_name: "Example", context: "station", latitude: 1, longitude: 2,
    }]);
    const fetch = vi.fn();
    vi.stubGlobal("fetch", fetch);
    const query = encodeURIComponent("दिल्ली %_ METRO");
    const response = await GET(new NextRequest("https://test/api/v1/places/search?q=" + query));
    expect(mocks.sql.mock.calls[0].slice(1)).toEqual([["% दिल्ली%", "% metro%"], "दिल्ली metro", "दिल्ली metro%"]);
    expect(await response.json()).toEqual({ places: [{
      id: "n1", displayName: { text: "Example" }, formattedAddress: "station", location: { latitude: 1, longitude: 2 },
    }] });
    expect(fetch).not.toHaveBeenCalled();
  });

  it("rejects wildcard-only local searches before touching the gazetteer", async () => {
    mocks.env.OSRM_URL = "http://routing.test";
    const response = await GET(new NextRequest("https://test/api/v1/places/search?q=___"));
    expect(response.status).toBe(400);
    expect(mocks.sql).not.toHaveBeenCalled();
  });

  it("rejects queries shorter than two characters", async () => {
    const fetch = vi.fn();
    vi.stubGlobal("fetch", fetch);
    const response = await GET(new NextRequest("https://test/api/v1/places/search?q=a"));
    expect(response.status).toBe(400);
    expect(fetch).not.toHaveBeenCalled();
  });

  it("reports missing server configuration", async () => {
    mocks.env.GOOGLE_MAPS_SERVER_API_KEY = "";
    const response = await GET(new NextRequest("https://test/api/v1/places/search?q=home"));
    expect(response.status).toBe(503);
  });

  it("forwards a bounded text search and returns Google results", async () => {
    const fetch = vi.fn().mockResolvedValue(new Response(JSON.stringify({ places: [{ id: "home" }] }), { status: 200 }));
    vi.stubGlobal("fetch", fetch);
    const response = await GET(new NextRequest("https://test/api/v1/places/search?q=%20home%20"));
    expect(response.status).toBe(200);
    expect(await response.json()).toEqual({ places: [{ id: "home" }] });
    expect(mocks.enforce).toHaveBeenCalledWith("places:device", 60, 60_000);
    const options = fetch.mock.calls[0][1];
    expect(JSON.parse(options.body)).toEqual({ textQuery: "home", maxResultCount: 8 });
  });

  it("maps Google failures to a 502 without exposing them as success", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(new Response("quota", { status: 429 })));
    const response = await GET(new NextRequest("https://test/api/v1/places/search?q=home"));
    expect(response.status).toBe(502);
    expect(await response.json()).toMatchObject({ error: "Places request failed", details: "quota" });
  });

  it("maps network failures through the common safe error handler", async () => {
    vi.stubGlobal("fetch", vi.fn().mockRejectedValue(new Error("network offline")));
    const response = await GET(new NextRequest("https://test/api/v1/places/search?q=home"));
    expect(response.status).toBe(500);
    expect(await response.json()).toEqual({ error: "Internal server error" });
  });
});

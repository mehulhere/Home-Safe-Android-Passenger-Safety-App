import { NextRequest } from "next/server";
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => {
  const sql = Object.assign(vi.fn(), { json: vi.fn((value: unknown) => value) });
  return { auth: vi.fn(), owned: vi.fn(), enforce: vi.fn(), sql };
});
vi.mock("@/src/lib/auth", () => ({ requireDevice: mocks.auth }));
vi.mock("@/src/lib/trips", () => ({ requireOwnedTrip: mocks.owned }));
vi.mock("@/src/lib/rate-limit", () => ({ enforceRateLimit: mocks.enforce }));
vi.mock("@/src/lib/db", () => ({ sql: mocks.sql }));

import { POST } from "./route";

const body = {
  clientEventId: "1d136e47-f15c-4b95-a426-b47c93c1b3d2",
  type: "LocationHeartbeat",
  occurredAt: "2026-08-16T22:00:00.000Z",
  latitude: 28.61,
  longitude: 77.2,
  accuracyMetres: 8,
  speedMetresPerSecond: 4,
  batteryPercent: 80,
  metadata: { state: "alarm" },
};

describe("POST /trips/:tripId/events", () => {
  beforeEach(() => {
    mocks.auth.mockReset().mockResolvedValue({ id: "device" });
    mocks.owned.mockReset().mockResolvedValue({ id: "trip" });
    mocks.enforce.mockReset();
    mocks.sql.mockReset().mockResolvedValue([]);
    mocks.sql.json.mockClear();
  });

  it("idempotently records the event and updates latest trip location", async () => {
    const response = await POST(request(body), context());
    expect(response.status).toBe(202);
    expect(await response.json()).toEqual({ accepted: true });
    expect(mocks.sql).toHaveBeenCalledOnce();
    expect(mocks.sql.json).toHaveBeenCalledWith({ state: "alarm" });
    expect(mocks.enforce).toHaveBeenCalledWith("events:device", 300, 60_000);
  });

  it("accepts missing speed and battery readings", async () => {
    expect((await POST(request({ ...body, speedMetresPerSecond: null, batteryPercent: null }), context())).status).toBe(202);
    const { speedMetresPerSecond, batteryPercent, ...withoutReadings } = body;
    expect((await POST(request(withoutReadings), context())).status).toBe(202);
    expect(mocks.sql.mock.calls[0].slice(8, 10)).toEqual([null, null]);
    expect(mocks.sql.mock.calls[1].slice(8, 10)).toEqual([null, null]);
  });

  it("rejects invalid telemetry before database writes", async () => {
    const response = await POST(request({ ...body, speedMetresPerSecond: -1 }), context());
    expect(response.status).toBe(400);
    expect(mocks.sql).not.toHaveBeenCalled();
  });
});

function request(value: unknown) {
  return new NextRequest("https://test/api/v1/trips/trip/events", { method: "POST", body: JSON.stringify(value) });
}

function context() {
  return { params: Promise.resolve({ tripId: "trip" }) };
}

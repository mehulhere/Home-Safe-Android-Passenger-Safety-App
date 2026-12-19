import { NextRequest } from "next/server";
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  auth: vi.fn(),
  owned: vi.fn(),
  enforce: vi.fn(),
  sql: vi.fn(),
  env: { APP_BASE_URL: "https://routeguard.test" },
}));
vi.mock("@/src/lib/auth", () => ({ requireDevice: mocks.auth }));
vi.mock("@/src/lib/trips", () => ({ requireOwnedTrip: mocks.owned }));
vi.mock("@/src/lib/rate-limit", () => ({ enforceRateLimit: mocks.enforce }));
vi.mock("@/src/lib/db", () => ({ sql: mocks.sql }));
vi.mock("@/src/lib/env", () => ({ env: mocks.env }));

import { POST } from "./route";

const body = {
  stage: "early_warning",
  idempotencyKey: "trip:early_warning",
  latitude: 28.61,
  longitude: 77.2,
  localTime: "10:00 PM IST",
};

describe("POST /trips/:tripId/alerts", () => {
  beforeEach(() => {
    mocks.auth.mockReset().mockResolvedValue({ id: "device" });
    mocks.owned.mockReset().mockResolvedValue({
      id: "trip",
      share_token: "share",
      passenger_name: "Asha",
      destination_label: "Home",
    });
    mocks.enforce.mockReset();
    mocks.sql.mockReset();
  });

  it("queues an early warning once", async () => {
    mocks.sql.mockResolvedValue([{ id: "job" }]);
    const response = await POST(request(body), context());
    expect(response.status).toBe(202);
    expect(await response.json()).toEqual({ accepted: true, duplicate: false });
    expect(mocks.enforce).toHaveBeenCalledWith("alerts:device", 12, 3_600_000);
  });

  it("reports a duplicate idempotency key without creating another job", async () => {
    mocks.sql.mockResolvedValue([]);
    const response = await POST(request(body), context());
    expect(await response.json()).toEqual({ accepted: true, duplicate: true });
  });

  it("queues emergency alerts with the capability tracking link", async () => {
    mocks.sql.mockImplementation((strings: TemplateStringsArray, ...values: unknown[]) => {
      expect(values).toContain("emergency");
      expect(values.some((value) => typeof value === "string" && value.includes("https://routeguard.test/e/share"))).toBe(true);
      return Promise.resolve([{ id: "job" }]);
    });
    const response = await POST(request({ ...body, stage: "emergency", idempotencyKey: "trip:emergency" }), context());
    expect(response.status).toBe(202);
  });

  it("queues a manual emergency alert before the phone has a location", async () => {
    mocks.sql.mockResolvedValue([{ id: "job" }]);
    const response = await POST(request({
      stage: "emergency", idempotencyKey: "trip:emergency", localTime: body.localTime, manual: true,
    }), context());
    expect(response.status).toBe(202);
    expect(mocks.sql.mock.calls[0].slice(1)).toContainEqual(expect.stringContaining("Asha requested help"));
    expect(mocks.sql.mock.calls[0].slice(1)).toContainEqual(expect.stringContaining("location: unavailable"));
  });

  it("rejects unsupported stages and unsafe coordinates", async () => {
    expect((await POST(request({ ...body, stage: "police_called" }), context())).status).toBe(400);
    expect((await POST(request({ ...body, latitude: 100 }), context())).status).toBe(400);
    expect((await POST(request({ ...body, latitude: undefined, stage: "emergency", manual: true }), context())).status).toBe(400);
    expect((await POST(request({ ...body, manual: true }), context())).status).toBe(400);
    expect(mocks.sql).not.toHaveBeenCalled();
  });
});

function request(value: unknown) {
  return new NextRequest("https://test/api/v1/trips/trip/alerts", { method: "POST", body: JSON.stringify(value) });
}

function context() {
  return { params: Promise.resolve({ tripId: "trip" }) };
}

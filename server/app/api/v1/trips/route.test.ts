import { NextRequest } from "next/server";
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => {
  const transaction = Object.assign(vi.fn(), { });
  const sql = Object.assign(vi.fn(), { begin: vi.fn() });
  return { auth: vi.fn(), enforce: vi.fn(), sql, transaction };
});
vi.mock("@/src/lib/auth", () => ({ requireDevice: mocks.auth }));
vi.mock("@/src/lib/rate-limit", () => ({ enforceRateLimit: mocks.enforce }));
vi.mock("@/src/lib/db", () => ({ sql: mocks.sql }));

import { POST } from "./route";

const body = {
  clientTripId: "9d136e47-f15c-4b95-a426-b47c93c1b3d2",
  passengerName: "Asha",
  destinationLabel: "Home",
  destination: { latitude: 28.7, longitude: 77.3 },
  encodedPolyline: "encoded",
  countryCode: "IN",
  emergencyNumber: "112",
  contacts: [{
    displayName: "Mehul",
    phoneNumberE164: "+919876543210",
    receivesEarlyWarning: true,
    receivesEmergencyAlert: true,
  }],
};

describe("POST /trips", () => {
  beforeEach(() => {
    mocks.auth.mockReset().mockResolvedValue({ id: "device" });
    mocks.enforce.mockReset();
    mocks.sql.begin.mockReset();
    mocks.transaction.mockReset();
  });

  it("creates a trip and contact preferences atomically", async () => {
    mocks.transaction
      .mockResolvedValueOnce([{ id: "trip", share_token: "share" }])
      .mockResolvedValueOnce([{ id: "contact" }])
      .mockResolvedValueOnce([]);
    mocks.sql.begin.mockImplementation(async (callback: (transaction: typeof mocks.transaction) => unknown) => callback(mocks.transaction));

    const response = await POST(request(body));

    expect(response.status).toBe(201);
    expect(await response.json()).toEqual({ tripId: "trip", shareToken: "share" });
    expect(mocks.transaction).toHaveBeenCalledTimes(3);
    expect(mocks.enforce).toHaveBeenCalledWith("trips:device", 30, 86_400_000);
  });

  it("defaults omitted contact alert preferences to enabled", async () => {
    mocks.transaction
      .mockResolvedValueOnce([{ id: "trip", share_token: "share" }])
      .mockResolvedValueOnce([{ id: "contact" }])
      .mockImplementationOnce((strings: TemplateStringsArray, ...values: unknown[]) => {
        expect(values).toContain(true);
        expect(values.filter((value) => value === true)).toHaveLength(2);
        return Promise.resolve([]);
      });
    mocks.sql.begin.mockImplementation(async (callback: (transaction: typeof mocks.transaction) => unknown) => callback(mocks.transaction));
    const contact = {
      displayName: body.contacts[0].displayName,
      phoneNumberE164: body.contacts[0].phoneNumberE164,
    };

    const response = await POST(request({ ...body, contacts: [contact] }));

    expect(response.status).toBe(201);
  });

  it("does not rewrite contact preferences when the same client trip is retried", async () => {
    mocks.transaction.mockResolvedValueOnce([]).mockResolvedValueOnce([{ id: "trip", share_token: "share" }]);
    mocks.sql.begin.mockImplementation(async (callback: (transaction: typeof mocks.transaction) => unknown) => callback(mocks.transaction));

    const response = await POST(request(body));

    expect(response.status).toBe(201);
    expect(await response.json()).toEqual({ tripId: "trip", shareToken: "share" });
    expect(mocks.transaction).toHaveBeenCalledTimes(2);
    expect(mocks.enforce).not.toHaveBeenCalled();
  });

  it("rejects country and emergency-number mismatches", async () => {
    const response = await POST(request({ ...body, emergencyNumber: "911" }));
    expect(response.status).toBe(400);
    expect(mocks.sql.begin).not.toHaveBeenCalled();
  });

  it("requires an emergency recipient, including after phone number deduplication", async () => {
    const contacts = [...body.contacts, { ...body.contacts[0], receivesEmergencyAlert: false }];
    expect((await POST(request({ ...body, contacts }))).status).toBe(400);
    expect(mocks.sql.begin).not.toHaveBeenCalled();
  });

  it("rejects impossible destination coordinates", async () => {
    const response = await POST(request({ ...body, destination: { latitude: 120, longitude: 77.3 } }));
    expect(response.status).toBe(400);
    expect(mocks.sql.begin).not.toHaveBeenCalled();
  });

  it("requires at least one valid E.164 contact", async () => {
    expect((await POST(request({ ...body, contacts: [] }))).status).toBe(400);
    expect((await POST(request({ ...body, contacts: [{ ...body.contacts[0], phoneNumberE164: "98765" }] }))).status).toBe(400);
    expect(mocks.sql.begin).not.toHaveBeenCalled();
  });
});

function request(value: unknown) {
  return new NextRequest("https://test/api/v1/trips", { method: "POST", body: JSON.stringify(value) });
}

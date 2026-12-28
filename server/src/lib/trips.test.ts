import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({ sql: vi.fn() }));
vi.mock("./db", () => ({ sql: mocks.sql }));

import { requireOwnedTrip } from "./trips";

const tripId = "20000000-0000-4000-8000-000000000001";

describe("trip ownership", () => {
  beforeEach(() => mocks.sql.mockReset());

  it("rejects malformed trip IDs before the ownership query", async () => {
    mocks.sql.mockResolvedValue([]);
    await expect(requireOwnedTrip("invalid", "device")).rejects.toMatchObject({ name: "ZodError" });
    expect(mocks.sql).not.toHaveBeenCalled();
  });

  it("returns an owned trip", async () => {
    const trip = { id: tripId, share_token: "share", passenger_name: "Asha", destination_label: "Home" };
    mocks.sql.mockResolvedValue([trip]);
    await expect(requireOwnedTrip(tripId, "device")).resolves.toEqual(trip);
  });

  it("uses the same not-found response for missing and unowned trips", async () => {
    mocks.sql.mockResolvedValue([]);
    await expect(requireOwnedTrip(tripId, "other-device")).rejects.toMatchObject({
      message: "Trip not found",
      status: 404,
    });
  });
});

import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({ sql: vi.fn() }));
vi.mock("./db", () => ({ sql: mocks.sql }));

import { requireOwnedTrip } from "./trips";

describe("trip ownership", () => {
  beforeEach(() => mocks.sql.mockReset());

  it("returns an owned trip", async () => {
    const trip = { id: "trip", share_token: "share", passenger_name: "Asha", destination_label: "Home" };
    mocks.sql.mockResolvedValue([trip]);
    await expect(requireOwnedTrip("trip", "device")).resolves.toEqual(trip);
  });

  it("uses the same not-found response for missing and unowned trips", async () => {
    mocks.sql.mockResolvedValue([]);
    await expect(requireOwnedTrip("trip", "other-device")).rejects.toMatchObject({
      message: "Trip not found",
      status: 404,
    });
  });
});

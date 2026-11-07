import { NextRequest } from "next/server";
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({ sql: vi.fn() }));
vi.mock("./db", () => ({ sql: mocks.sql }));

import { requireDevice } from "./auth";

describe("device authentication", () => {
  beforeEach(() => mocks.sql.mockReset());

  it("rejects a missing bearer token without querying the database", async () => {
    await expect(requireDevice(new NextRequest("https://test"))).rejects.toMatchObject({
      message: "Missing device token",
      status: 401,
    });
    expect(mocks.sql).not.toHaveBeenCalled();
  });

  it("rejects an unknown or revoked token", async () => {
    mocks.sql.mockResolvedValue([]);
    const request = new NextRequest("https://test", { headers: { authorization: "Bearer unknown" } });
    await expect(requireDevice(request)).rejects.toMatchObject({ message: "Invalid device token", status: 401 });
  });

  it("returns the authenticated device identity", async () => {
    mocks.sql.mockResolvedValue([{ id: "device", installation_id: "installation" }]);
    const request = new NextRequest("https://test", { headers: { authorization: "Bearer valid" } });
    await expect(requireDevice(request)).resolves.toEqual({ id: "device", installationId: "installation" });
  });
});

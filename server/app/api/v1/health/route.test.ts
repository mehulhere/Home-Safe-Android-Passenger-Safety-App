import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({ sql: vi.fn() }));
vi.mock("@/src/lib/db", () => ({ sql: mocks.sql }));

import { GET, healthResponse } from "./route";

describe("GET /health", () => {
  beforeEach(() => mocks.sql.mockReset());

  it("reports a healthy database", async () => {
    mocks.sql.mockResolvedValue([{ one: 1 }]);
    const response = await GET();
    expect(response.status).toBe(200);
    expect(await response.json()).toMatchObject({ status: "ok", database: "ok" });
  });

  it("reports degraded service when PostgreSQL is unavailable", async () => {
    const response = await healthResponse(async () => { throw new Error("offline"); });
    expect(response.status).toBe(503);
    expect(await response.json()).toMatchObject({ status: "degraded", database: "unavailable" });
  });
});

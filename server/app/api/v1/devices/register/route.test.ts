import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({ sql: vi.fn(), enforce: vi.fn(), ip: vi.fn(() => "203.0.113.1") }));
vi.mock("@/src/lib/db", () => ({ sql: mocks.sql }));
vi.mock("@/src/lib/rate-limit", () => ({ enforceRateLimit: mocks.enforce, requestIp: mocks.ip }));

import { POST } from "./route";

describe("POST /devices/register", () => {
  beforeEach(() => {
    mocks.sql.mockReset();
    mocks.enforce.mockReset();
    mocks.ip.mockClear();
  });

  it("registers legacy installations with a generated token", async () => {
    mocks.sql.mockResolvedValue([{ id: "device-id" }]);
    const response = await POST(new Request("https://test/api/v1/devices/register", {
      method: "POST",
      body: JSON.stringify({ installationId: "7d136e47-f15c-4b95-a426-b47c93c1b3d2", displayName: " Asha " }),
    }));
    const body = await response.json();
    expect(response.status).toBe(201);
    expect(body.deviceId).toBe("device-id");
    expect(body.token).toMatch(/^[A-Za-z0-9_-]{43}$/);
    expect(mocks.enforce).toHaveBeenCalledWith("register:203.0.113.1", 10, 3_600_000);
  });

  it("stores a missing optional display name as null", async () => {
    mocks.sql.mockImplementation((strings: TemplateStringsArray, ...values: unknown[]) => {
      expect(values).toContain(null);
      return Promise.resolve([{ id: "device-id" }]);
    });
    const response = await POST(new Request("https://test/api/v1/devices/register", {
      method: "POST",
      body: JSON.stringify({ installationId: "7d136e47-f15c-4b95-a426-b47c93c1b3d2" }),
    }));
    expect(response.status).toBe(201);
  });

  it("refuses to change the credential of an existing installation", async () => {
    mocks.sql.mockResolvedValue([]);
    const response = await POST(new Request("https://test/api/v1/devices/register", {
      method: "POST",
      body: JSON.stringify({ installationId: "7d136e47-f15c-4b95-a426-b47c93c1b3d2" }),
    }));
    expect(response.status).toBe(409);
    expect(await response.json()).toEqual({ error: "Installation is already registered" });
  });

  it("rejects malformed installation identifiers", async () => {
    const response = await POST(new Request("https://test/api/v1/devices/register", {
      method: "POST",
      body: JSON.stringify({ installationId: "not-a-uuid" }),
    }));
    expect(response.status).toBe(400);
    expect(mocks.sql).not.toHaveBeenCalled();
  });

  it("returns rate-limit errors without touching the database", async () => {
    const { AuthError } = await import("@/src/lib/http");
    mocks.enforce.mockImplementation(() => { throw new AuthError("Rate limit exceeded", 429); });
    const response = await POST(new Request("https://test/api/v1/devices/register", {
      method: "POST",
      body: JSON.stringify({ installationId: "7d136e47-f15c-4b95-a426-b47c93c1b3d2" }),
    }));
    expect(response.status).toBe(429);
    expect(mocks.sql).not.toHaveBeenCalled();
  });
});

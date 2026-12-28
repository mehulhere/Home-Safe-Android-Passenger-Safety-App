import { NextRequest } from "next/server";
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({ auth: vi.fn(), sql: vi.fn(), deleteObject: vi.fn() }));
vi.mock("@/src/lib/auth", () => ({ requireDevice: mocks.auth }));
vi.mock("@/src/lib/db", () => ({ sql: mocks.sql }));
vi.mock("@/src/lib/storage", () => ({ deleteEvidenceObject: mocks.deleteObject }));

import { DELETE } from "./route";

describe("DELETE /evidence/:evidenceId", () => {
  beforeEach(() => {
    mocks.auth.mockReset().mockResolvedValue({ id: "device" });
    mocks.sql.mockReset();
    mocks.deleteObject.mockReset().mockResolvedValue(undefined);
  });

  it("rejects malformed evidence IDs before querying or deleting", async () => {
    mocks.sql.mockResolvedValue([]);
    const response = await DELETE(request(), { params: Promise.resolve({ evidenceId: "invalid" }) });
    expect(response.status).toBe(400);
    expect(mocks.sql).not.toHaveBeenCalled();
    expect(mocks.deleteObject).not.toHaveBeenCalled();
  });

  it("deletes an owned object before deleting its database record", async () => {
    mocks.sql.mockResolvedValueOnce([{ object_key: "trips/trip/photo.jpg" }]).mockResolvedValueOnce([]);
    const response = await DELETE(request(), context());
    expect(response.status).toBe(200);
    expect(await response.json()).toEqual({ deleted: true });
    expect(mocks.deleteObject).toHaveBeenCalledWith("trips/trip/photo.jpg");
    expect(mocks.sql).toHaveBeenCalledTimes(2);
  });

  it("does not reveal or delete unowned evidence", async () => {
    mocks.sql.mockResolvedValue([]);
    const response = await DELETE(request(), context());
    expect(response.status).toBe(404);
    expect(mocks.deleteObject).not.toHaveBeenCalled();
    expect(mocks.sql).toHaveBeenCalledOnce();
  });

  it("keeps the database row when object deletion fails", async () => {
    mocks.sql.mockResolvedValueOnce([{ object_key: "trips/trip/photo.jpg" }]);
    mocks.deleteObject.mockRejectedValue(new Error("storage offline"));
    const response = await DELETE(request(), context());
    expect(response.status).toBe(500);
    expect(mocks.sql).toHaveBeenCalledOnce();
  });
});

function request() {
  return new NextRequest("https://test/api/v1/evidence/evidence", { method: "DELETE" });
}

function context() {
  return { params: Promise.resolve({ evidenceId: "20000000-0000-4000-8000-000000000002" }) };
}

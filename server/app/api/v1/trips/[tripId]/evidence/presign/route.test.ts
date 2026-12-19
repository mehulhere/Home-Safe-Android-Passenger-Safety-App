import { NextRequest } from "next/server";
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  auth: vi.fn(), owned: vi.fn(), enforce: vi.fn(), sql: vi.fn(), uploadUrl: vi.fn(),
}));
vi.mock("@/src/lib/auth", () => ({ requireDevice: mocks.auth }));
vi.mock("@/src/lib/trips", () => ({ requireOwnedTrip: mocks.owned }));
vi.mock("@/src/lib/rate-limit", () => ({ enforceRateLimit: mocks.enforce }));
vi.mock("@/src/lib/db", () => ({ sql: mocks.sql }));
vi.mock("@/src/lib/storage", () => ({ createEvidenceUploadUrl: mocks.uploadUrl }));

import { POST } from "./route";

const body = {
  clientEvidenceId: "2d136e47-f15c-4b95-a426-b47c93c1b3d2",
  capturedAt: "2026-08-16T22:00:00.000Z",
  contentType: "image/jpeg",
  byteSize: 200_000,
  personConfidence: 0.91,
  latitude: 28.61,
  longitude: 77.2,
};

describe("POST /trips/:tripId/evidence/presign", () => {
  beforeEach(() => {
    mocks.auth.mockReset().mockResolvedValue({ id: "device" });
    mocks.owned.mockReset().mockResolvedValue({ id: "trip" });
    mocks.enforce.mockReset();
    mocks.sql.mockReset().mockResolvedValue([{ id: "evidence", object_key: "trips/trip/evidence.jpg" }]);
    mocks.uploadUrl.mockReset().mockResolvedValue("https://signed.test/upload");
  });

  it("creates a JPEG evidence record and signed upload URL", async () => {
    const response = await POST(request(body), context());
    expect(response.status).toBe(201);
    expect(await response.json()).toEqual({
      evidenceId: "evidence",
      uploadUrl: "https://signed.test/upload",
      objectKey: "trips/trip/evidence.jpg",
    });
    expect(mocks.uploadUrl).toHaveBeenCalledWith("trips/trip/evidence.jpg", "image/jpeg", body.byteSize);
    expect(mocks.enforce).toHaveBeenCalledWith("evidence:device", 120, 60_000);
  });

  it("supports WebP and uses the existing object on an idempotent retry", async () => {
    mocks.sql.mockResolvedValue([{ id: "existing", object_key: "trips/trip/existing.webp" }]);
    const response = await POST(request({ ...body, contentType: "image/webp" }), context());
    expect((await response.json()).objectKey).toBe("trips/trip/existing.webp");
    expect(mocks.uploadUrl).toHaveBeenCalledWith("trips/trip/existing.webp", "image/webp", body.byteSize);
  });

  it("does not sign a retry that conflicts with the recorded file type or length", async () => {
    mocks.sql.mockResolvedValue([]);
    expect((await POST(request(body), context())).status).toBe(409);
    expect(mocks.uploadUrl).not.toHaveBeenCalled();
  });

  it("rejects oversized, non-person, or unsupported evidence", async () => {
    expect((await POST(request({ ...body, byteSize: 5_000_001 }), context())).status).toBe(400);
    expect((await POST(request({ ...body, personConfidence: 1.1 }), context())).status).toBe(400);
    expect((await POST(request({ ...body, contentType: "video/mp4" }), context())).status).toBe(400);
    expect(mocks.sql).not.toHaveBeenCalled();
  });
});

function request(value: unknown) {
  return new NextRequest("https://test/api/v1/trips/trip/evidence/presign", { method: "POST", body: JSON.stringify(value) });
}

function context() {
  return { params: Promise.resolve({ tripId: "trip" }) };
}

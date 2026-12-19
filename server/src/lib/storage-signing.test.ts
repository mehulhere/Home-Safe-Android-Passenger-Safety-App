import { expect, it, vi } from "vitest";

vi.mock("./env", () => ({
  env: {
    S3_ENDPOINT: "https://storage.example.test",
    S3_REGION: "us-east-1",
    S3_BUCKET: "test-evidence",
    S3_FORCE_PATH_STYLE: true,
    S3_ACCESS_KEY_ID: "test",
    S3_SECRET_ACCESS_KEY: "test",
  },
}));

import { createEvidenceUploadUrl } from "./storage";

it("signs the phone's JPEG headers without requiring an empty-body checksum", async () => {
  const url = new URL(await createEvidenceUploadUrl("trips/one/photo.jpg", "image/jpeg", 12345));
  expect(url.searchParams.get("X-Amz-SignedHeaders")?.split(";")).toEqual(
    expect.arrayContaining(["content-length", "content-type", "host"]),
  );
  expect(url.searchParams.has("x-amz-checksum-crc32")).toBe(false);
  expect(url.searchParams.has("x-amz-sdk-checksum-algorithm")).toBe(false);
});

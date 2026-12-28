import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({ send: vi.fn(), signedUrl: vi.fn() }));
vi.mock("@aws-sdk/client-s3", () => ({
  S3Client: class { send = mocks.send; },
  PutObjectCommand: class { constructor(public input: unknown) {} },
  HeadObjectCommand: class { constructor(public input: unknown) {} },
  GetObjectCommand: class { constructor(public input: unknown) {} },
  DeleteObjectCommand: class { constructor(public input: unknown) {} },
}));
vi.mock("@aws-sdk/s3-request-presigner", () => ({ getSignedUrl: mocks.signedUrl }));

import { DeleteObjectCommand } from "@aws-sdk/client-s3";
import { env } from "./env";
import { uploadedEvidenceUrl, createEvidenceReadUrl, createEvidenceUploadUrl, deleteEvidenceObject } from "./storage";

describe("evidence object storage", () => {
  beforeEach(() => {
    mocks.send.mockReset();
    mocks.signedUrl.mockReset().mockResolvedValue("https://signed.test/object");
  });

  it("creates five-minute content-type-bound upload URLs", async () => {
    await expect(createEvidenceUploadUrl("trips/one/photo.jpg", "image/jpeg", 12345))
      .resolves.toBe("https://signed.test/object");
    const command = mocks.signedUrl.mock.calls[0][1];
    expect(command.input).toMatchObject({ Key: "trips/one/photo.jpg", ContentType: "image/jpeg", ContentLength: 12345 });
    expect(mocks.signedUrl.mock.calls[0][2]).toMatchObject({ expiresIn: 300 });
  });

  it("creates five-minute read URLs", async () => {
    await createEvidenceReadUrl("trips/one/photo.jpg");
    expect(mocks.signedUrl.mock.calls[0][1].input).toMatchObject({ Key: "trips/one/photo.jpg" });
    expect(mocks.signedUrl.mock.calls[0][2]).toEqual({ expiresIn: 300 });
  });

  it("publishes only uploaded objects with the expected length", async () => {
    mocks.send.mockRejectedValueOnce({ $metadata: { httpStatusCode: 404 } })
      .mockResolvedValueOnce({ ContentLength: 1 }).mockResolvedValueOnce({ ContentLength: 12 });
    expect(await uploadedEvidenceUrl("photo", 12)).toBeNull();
    expect(await uploadedEvidenceUrl("photo", 12)).toBeNull();
    expect(mocks.signedUrl).not.toHaveBeenCalled();
    expect(await uploadedEvidenceUrl("photo", 12)).toBe("https://signed.test/object");
  });

  it("deletes only the requested object", async () => {
    mocks.send.mockResolvedValue({});
    await deleteEvidenceObject("trips/one/photo.jpg");
    expect(mocks.send).toHaveBeenCalledOnce();
    expect(mocks.send.mock.calls[0][0]).toBeInstanceOf(DeleteObjectCommand);
    expect(mocks.send.mock.calls[0][0].input).toMatchObject({ Bucket: env.S3_BUCKET, Key: "trips/one/photo.jpg" });
  });
});

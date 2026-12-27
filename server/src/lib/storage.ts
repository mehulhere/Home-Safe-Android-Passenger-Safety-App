import { DeleteObjectCommand, GetObjectCommand, HeadObjectCommand, PutObjectCommand, S3Client } from "@aws-sdk/client-s3";
import { getSignedUrl } from "@aws-sdk/s3-request-presigner";
import { env } from "./env";

const client = new S3Client({
  endpoint: env.S3_ENDPOINT,
  region: env.S3_REGION,
  forcePathStyle: env.S3_FORCE_PATH_STYLE,
  // The phone supplies the bytes later. A checksum calculated here would describe an empty body.
  requestChecksumCalculation: "WHEN_REQUIRED",
  credentials: {
    accessKeyId: env.S3_ACCESS_KEY_ID,
    secretAccessKey: env.S3_SECRET_ACCESS_KEY,
  },
});

export async function createEvidenceUploadUrl(objectKey: string, contentType: string, byteSize: number) {
  return getSignedUrl(client, new PutObjectCommand({
    Bucket: env.S3_BUCKET,
    Key: objectKey,
    ContentType: contentType,
    ContentLength: byteSize,
  }), { expiresIn: 300, signableHeaders: new Set(["content-type", "content-length"]) });
}

export async function deleteEvidenceObject(objectKey: string) {
  await client.send(new DeleteObjectCommand({ Bucket: env.S3_BUCKET, Key: objectKey }));
}

export async function uploadedEvidenceUrl(objectKey: string, byteSize: number) {
  try {
    const object = await client.send(new HeadObjectCommand({ Bucket: env.S3_BUCKET, Key: objectKey }),
      { abortSignal: AbortSignal.timeout(4000) });
    if (object.ContentLength !== byteSize) return null;
    return await createEvidenceReadUrl(objectKey);
  } catch (error) {
    if ((error as { $metadata?: { httpStatusCode?: number } })?.$metadata?.httpStatusCode !== 404) {
      console.warn("Could not verify incident image availability");
    }
    return null;
  }
}

export async function createEvidenceReadUrl(objectKey: string) {
  return getSignedUrl(client, new GetObjectCommand({
    Bucket: env.S3_BUCKET,
    Key: objectKey,
  }), { expiresIn: 300 });
}

import { DeleteObjectCommand, GetObjectCommand, PutObjectCommand, S3Client } from "@aws-sdk/client-s3";
import { getSignedUrl } from "@aws-sdk/s3-request-presigner";
import { env } from "./env";

const client = new S3Client({
  endpoint: env.S3_ENDPOINT,
  region: env.S3_REGION,
  forcePathStyle: env.S3_FORCE_PATH_STYLE,
  credentials: {
    accessKeyId: env.S3_ACCESS_KEY_ID,
    secretAccessKey: env.S3_SECRET_ACCESS_KEY,
  },
});

export async function createEvidenceUploadUrl(objectKey: string, contentType: string) {
  return getSignedUrl(client, new PutObjectCommand({
    Bucket: env.S3_BUCKET,
    Key: objectKey,
    ContentType: contentType,
  }), { expiresIn: 300 });
}

export async function deleteEvidenceObject(objectKey: string) {
  await client.send(new DeleteObjectCommand({ Bucket: env.S3_BUCKET, Key: objectKey }));
}

export async function createEvidenceReadUrl(objectKey: string) {
  return getSignedUrl(client, new GetObjectCommand({
    Bucket: env.S3_BUCKET,
    Key: objectKey,
  }), { expiresIn: 300 });
}

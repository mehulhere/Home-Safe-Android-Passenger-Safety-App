import { z } from "zod";

const schema = z.object({
  APP_BASE_URL: z.string().url().default("http://localhost:3000"),
  DATABASE_URL: z.string().default("postgres://routeguard:routeguard@localhost:5432/routeguard"),
  DATABASE_POOL_MAX: z.coerce.number().int().positive().default(20),
  DEVICE_TOKEN_PEPPER: z.string().min(16).default("development-only-change-before-production"),
  GOOGLE_MAPS_SERVER_API_KEY: z.string().default(""),
  OSRM_URL: z.union([z.literal(""), z.string().url()]).default(""),
  SMS_PROVIDER: z.enum(["disabled", "console", "twilio"]).default(process.env.NODE_ENV === "production" ? "disabled" : "console"),
  TWILIO_ACCOUNT_SID: z.string().default(""),
  TWILIO_AUTH_TOKEN: z.string().default(""),
  TWILIO_FROM_NUMBER: z.string().default(""),
  S3_ENDPOINT: z.string().url().default("http://localhost:9000"),
  S3_REGION: z.string().default("us-east-1"),
  S3_BUCKET: z.string().default("routeguard-evidence"),
  S3_ACCESS_KEY_ID: z.string().default("routeguard"),
  S3_SECRET_ACCESS_KEY: z.string().default("replace-me"),
  S3_FORCE_PATH_STYLE: z.string().default("true").transform((value) => value === "true"),
  WORKER_POLL_MS: z.coerce.number().int().positive().default(1000),
  WORKER_BATCH_SIZE: z.coerce.number().int().min(1).max(100).default(20),
});

export const env = schema.parse(process.env);


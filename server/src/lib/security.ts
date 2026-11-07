import { createHash, randomBytes, timingSafeEqual } from "node:crypto";
import { env } from "./env";

export function createDeviceToken() {
  return randomBytes(32).toString("base64url");
}

export function hashDeviceToken(token: string) {
  return createHash("sha256").update(`${env.DEVICE_TOKEN_PEPPER}:${token}`).digest("hex");
}

export function constantTimeHexEquals(left: string, right: string) {
  if (left.length !== right.length) return false;
  if (!/^(?:[0-9a-fA-F]{2})+$/.test(left) || !/^(?:[0-9a-fA-F]{2})+$/.test(right)) return false;
  return timingSafeEqual(Buffer.from(left, "hex"), Buffer.from(right, "hex"));
}

export function createShareToken() {
  return randomBytes(24).toString("base64url");
}

import type { NextRequest } from "next/server";
import { AuthError } from "./http";

type Bucket = {
  count: number;
  resetsAt: number;
};

const globalForLimits = globalThis as unknown as { routeGuardRateLimits?: Map<string, Bucket> };
const buckets = globalForLimits.routeGuardRateLimits ?? new Map<string, Bucket>();
globalForLimits.routeGuardRateLimits = buckets;

export function requestIp(request: NextRequest | Request) {
  const forwarded = request.headers.get("x-forwarded-for")?.split(",")[0]?.trim();
  return forwarded || request.headers.get("x-real-ip") || "unknown";
}

export function enforceRateLimit(key: string, limit: number, windowMillis: number, now = Date.now()) {
  const bucket = buckets.get(key);
  if (!bucket || bucket.resetsAt <= now) {
    if (bucket) buckets.delete(key);
    compact(now);
    buckets.set(key, { count: 1, resetsAt: now + windowMillis });
    return;
  }
  if (bucket.count >= limit) throw new AuthError("Rate limit exceeded", 429);
  bucket.count += 1;
}

function compact(now: number) {
  if (buckets.size < 100_000) return;
  for (const [key, bucket] of buckets) {
    if (bucket.resetsAt <= now) buckets.delete(key);
    if (buckets.size < 90_000) break;
  }
  while (buckets.size >= 100_000) {
    const oldest = buckets.keys().next().value as string | undefined;
    if (!oldest) break;
    buckets.delete(oldest);
  }
}

export function clearRateLimitsForTest() {
  buckets.clear();
}


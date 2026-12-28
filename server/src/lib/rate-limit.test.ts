import { beforeEach, describe, expect, it } from "vitest";
import { clearRateLimitsForTest, enforceRateLimit, requestIp } from "./rate-limit";

describe("rate limits", () => {
  beforeEach(clearRateLimitsForTest);

  it("rejects requests after the configured limit", () => {
    enforceRateLimit("device:one", 2, 1_000, 0);
    enforceRateLimit("device:one", 2, 1_000, 1);
    expect(() => enforceRateLimit("device:one", 2, 1_000, 2)).toThrow("Rate limit exceeded");
  });

  it("opens a new bucket after the window", () => {
    enforceRateLimit("device:one", 1, 1_000, 0);
    expect(() => enforceRateLimit("device:one", 1, 1_000, 1_000)).not.toThrow();
  });

  it("keeps limits isolated by key", () => {
    enforceRateLimit("device:one", 1, 1_000, 0);
    expect(() => enforceRateLimit("device:two", 1, 1_000, 0)).not.toThrow();
  });

  it("prefers the first forwarded IP then real IP then unknown", () => {
    expect(requestIp(new Request("https://test", { headers: { "x-forwarded-for": " 203.0.113.8, 10.0.0.1 " } }))).toBe("203.0.113.8");
    expect(requestIp(new Request("https://test", { headers: { "x-real-ip": "198.51.100.2" } }))).toBe("198.51.100.2");
    expect(requestIp(new Request("https://test"))).toBe("unknown");
  });

  function fillLiveBuckets() {
    for (let index = 0; index < 100_000; index += 1) {
      enforceRateLimit(`live:${index}`, 1, 60_000, 0);
    }
  }

  it("keeps the oldest key limited when it retries at capacity", () => {
    fillLiveBuckets();
    expect(() => enforceRateLimit("live:0", 1, 60_000, 1)).toThrow("Rate limit exceeded");
  });

  it("keeps the oldest key limited when another live key retries at capacity", () => {
    fillLiveBuckets();
    expect(() => enforceRateLimit("live:1", 1, 60_000, 1)).toThrow("Rate limit exceeded");
    expect(() => enforceRateLimit("live:0", 1, 60_000, 2)).toThrow("Rate limit exceeded");
  });

  it("reclaims expired buckets before evicting the oldest live key", () => {
    enforceRateLimit("oldest", 1, 60_000, 0);
    for (let index = 1; index < 100_000; index += 1) {
      enforceRateLimit(`expired:${index}`, 1, 1, 0);
    }

    enforceRateLimit("fresh", 1, 1_000, 2);
    const { routeGuardRateLimits } = globalThis as typeof globalThis & { routeGuardRateLimits: Map<string, unknown> };
    expect(routeGuardRateLimits.size).toBeLessThan(100_000);
    expect(() => enforceRateLimit("oldest", 1, 60_000, 2)).toThrow("Rate limit exceeded");
  });

  it("treats a renewed window as newer than still-live windows at eviction", () => {
    enforceRateLimit("renewed", 1, 10, 0);
    enforceRateLimit("older", 1, 60_000, 1);
    enforceRateLimit("renewed", 1, 10, 10);
    for (let i = 2; i < 100_000; i++) enforceRateLimit(`fill:${i}`, 1, 60_000, 11);
    enforceRateLimit("newest", 1, 60_000, 12);
    expect(() => enforceRateLimit("renewed", 1, 10, 13)).toThrow("Rate limit exceeded");
    expect(() => enforceRateLimit("older", 1, 60_000, 13)).not.toThrow();
  });

  it("evicts the oldest live bucket when all capacity entries are still active", () => {
    fillLiveBuckets();
    enforceRateLimit("newest", 1, 60_000, 1);

    expect(() => enforceRateLimit("live:1", 1, 60_000, 1)).toThrow("Rate limit exceeded");
    expect(() => enforceRateLimit("live:0", 1, 60_000, 1)).not.toThrow();
  });
});

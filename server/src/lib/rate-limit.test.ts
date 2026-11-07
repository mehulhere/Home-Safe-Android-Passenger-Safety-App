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

  it("compacts expired buckets when the bounded map reaches capacity", () => {
    for (let index = 0; index < 100_000; index += 1) {
      enforceRateLimit(`expired:${index}`, 1, 1, 0);
    }
    expect(() => enforceRateLimit("fresh", 1, 1_000, 2)).not.toThrow();
  });

  it("evicts the oldest live bucket when all capacity entries are still active", () => {
    for (let index = 0; index < 100_000; index += 1) {
      enforceRateLimit(`live:${index}`, 1, 60_000, 0);
    }

    enforceRateLimit("newest", 1, 60_000, 1);

    expect(() => enforceRateLimit("live:0", 1, 60_000, 1)).not.toThrow();
  });
});

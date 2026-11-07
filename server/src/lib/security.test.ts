import { describe, expect, it } from "vitest";
import { constantTimeHexEquals, createDeviceToken, createShareToken, hashDeviceToken } from "./security";

describe("device tokens", () => {
  it("creates non-repeating high-entropy tokens", () => {
    const first = createDeviceToken();
    const second = createDeviceToken();
    expect(first).not.toBe(second);
    expect(first.length).toBeGreaterThan(30);
  });

  it("hashes tokens deterministically and compares hashes safely", () => {
    const first = hashDeviceToken("same-token");
    const second = hashDeviceToken("same-token");
    const other = hashDeviceToken("other-token");
    expect(constantTimeHexEquals(first, second)).toBe(true);
    expect(constantTimeHexEquals(first, other)).toBe(false);
  });

  it("rejects differently sized or malformed hexadecimal input", () => {
    expect(constantTimeHexEquals("aa", "aaaa")).toBe(false);
    expect(constantTimeHexEquals("zz", "yy")).toBe(false);
    expect(constantTimeHexEquals("0", "0")).toBe(false);
  });

  it("creates non-repeating capability share tokens", () => {
    const first = createShareToken();
    const second = createShareToken();
    expect(first).not.toBe(second);
    expect(first).toMatch(/^[A-Za-z0-9_-]{32}$/);
  });
});

import { afterEach, describe, expect, it, vi } from "vitest";
import { env } from "../env";
import { ConsoleSmsProvider } from "./console-sms";
import { createSmsProvider } from ".";
import { TwilioSmsProvider } from "./twilio-sms";

describe("console SMS provider", () => {
  afterEach(() => vi.restoreAllMocks());

  it("returns a sent result without contacting a network provider", async () => {
    const log = vi.spyOn(console, "info").mockImplementation(() => undefined);
    const result = await new ConsoleSmsProvider().send({ to: "+14155552671", body: "warning" });
    expect(result.status).toBe("sent");
    expect(result.providerMessageId).toMatch(/^console-\d+$/);
    expect(log).toHaveBeenCalledWith("[console-sms]", { to: "+14155552671", body: "warning" });
  });

  it("is selected when the deployment is in console mode", () => {
    const previous = env.SMS_PROVIDER;
    env.SMS_PROVIDER = "console";
    expect(createSmsProvider()).toBeInstanceOf(ConsoleSmsProvider);
    env.SMS_PROVIDER = previous;
  });

  it("never substitutes a fake delivery when SMS is disabled", () => {
    const previous = env.SMS_PROVIDER;
    try {
      env.SMS_PROVIDER = "disabled";
      expect(() => createSmsProvider()).toThrow("SMS delivery is disabled");
    } finally {
      env.SMS_PROVIDER = previous;
    }
  });

  it("selects Twilio only when explicitly configured", () => {
    const previous = env.SMS_PROVIDER;
    env.SMS_PROVIDER = "twilio";
    expect(createSmsProvider()).toBeInstanceOf(TwilioSmsProvider);
    env.SMS_PROVIDER = previous;
  });
});

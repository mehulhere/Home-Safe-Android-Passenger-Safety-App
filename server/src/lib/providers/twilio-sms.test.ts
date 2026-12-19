import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({ create: vi.fn(), factory: vi.fn() }));
vi.mock("twilio", () => ({
  default: (...args: unknown[]) => {
    mocks.factory(...args);
    return { messages: { create: mocks.create } };
  },
}));

import { env } from "../env";
import { TwilioSmsProvider } from "./twilio-sms";

describe("Twilio SMS provider", () => {
  const original = {
    sid: env.TWILIO_ACCOUNT_SID,
    token: env.TWILIO_AUTH_TOKEN,
    from: env.TWILIO_FROM_NUMBER,
  };

  beforeEach(() => {
    mocks.create.mockReset();
    mocks.factory.mockReset();
    env.TWILIO_ACCOUNT_SID = "AC_test";
    env.TWILIO_AUTH_TOKEN = "secret";
    env.TWILIO_FROM_NUMBER = "+14155550000";
  });

  afterEach(() => {
    env.TWILIO_ACCOUNT_SID = original.sid;
    env.TWILIO_AUTH_TOKEN = original.token;
    env.TWILIO_FROM_NUMBER = original.from;
  });

  it("sends through Twilio and returns the provider identifier", async () => {
    mocks.create.mockResolvedValue({ sid: "SM123" });
    const provider = new TwilioSmsProvider();
    await expect(provider.send({ to: "+14155552671", body: "warning" })).resolves.toEqual({
      providerMessageId: "SM123",
      status: "accepted",
    });
    expect(mocks.factory).toHaveBeenCalledWith("AC_test", "secret", { timeout: 20_000 });
    expect(mocks.create).toHaveBeenCalledWith({
      to: "+14155552671",
      from: "+14155550000",
      body: "warning",
    });
  });

  it("refuses to send when the configured sender is missing", async () => {
    env.TWILIO_FROM_NUMBER = "";
    await expect(new TwilioSmsProvider().send({ to: "+14155552671", body: "warning" }))
      .rejects.toThrow("TWILIO_FROM_NUMBER is required");
    expect(mocks.create).not.toHaveBeenCalled();
  });
});

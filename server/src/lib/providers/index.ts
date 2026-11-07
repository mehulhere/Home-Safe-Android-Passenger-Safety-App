import { env } from "../env";
import { ConsoleSmsProvider } from "./console-sms";
import type { SmsProvider } from "./sms";
import { TwilioSmsProvider } from "./twilio-sms";

export function createSmsProvider(): SmsProvider {
  return env.SMS_PROVIDER === "twilio" ? new TwilioSmsProvider() : new ConsoleSmsProvider();
}


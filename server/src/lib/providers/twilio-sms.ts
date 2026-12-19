import twilio from "twilio";
import { env } from "../env";
import type { SmsProvider } from "./sms";

export class TwilioSmsProvider implements SmsProvider {
  private readonly client = twilio(env.TWILIO_ACCOUNT_SID, env.TWILIO_AUTH_TOKEN, { timeout: 20_000 });

  async send(request: { to: string; body: string }) {
    if (!env.TWILIO_FROM_NUMBER) throw new Error("TWILIO_FROM_NUMBER is required");
    const message = await this.client.messages.create({
      to: request.to,
      from: env.TWILIO_FROM_NUMBER,
      body: request.body,
    });
    return { providerMessageId: message.sid, status: "accepted" as const };
  }
}


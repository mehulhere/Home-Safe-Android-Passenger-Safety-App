import type { SmsProvider } from "./sms";

export class ConsoleSmsProvider implements SmsProvider {
  async send(request: { to: string; body: string }) {
    console.info("[console-sms]", request);
    return { providerMessageId: `console-${Date.now()}`, status: "sent" as const };
  }
}


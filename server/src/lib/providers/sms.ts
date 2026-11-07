export type SmsRequest = {
  to: string;
  body: string;
};

export type SmsResult = {
  providerMessageId: string;
  status: "accepted" | "sent";
};

export interface SmsProvider {
  send(request: SmsRequest): Promise<SmsResult>;
}


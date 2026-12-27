import { setTimeout as wait } from "node:timers/promises";
import { sql } from "../lib/db";
import { env } from "../lib/env";
import { createSmsProvider } from "../lib/providers";
import type { SmsResult } from "../lib/providers/sms";

const provider = createSmsProvider();

export type ClaimedJob = {
  id: string;
  trip_id: string;
  stage: "early_warning" | "emergency";
  message_body: string;
  attempts: number;
  provider_result: DeliveryReceipt[] | null;
};

type DeliveryReceipt = SmsResult & { contactId: string };
type Claim = () => Promise<ClaimedJob[]>;
type Process = (job: ClaimedJob) => Promise<void>;
type Sleep = (milliseconds: number) => Promise<void>;

export async function claimJobs() {
  return sql.begin(async (transaction) => {
    await transaction`
      update alert_jobs
      set status = case when attempts >= 5 then 'failed' else 'pending' end, locked_at = null
      where status = 'processing' and locked_at < now() - interval '2 minutes'
    `;
    const jobs = await transaction<ClaimedJob[]>`
      select id, trip_id, stage, message_body, attempts, provider_result
      from alert_jobs
      where status = 'pending' and available_at <= now()
      order by created_at
      for update skip locked
      limit ${env.WORKER_BATCH_SIZE}
    `;
    if (jobs.length) {
      await transaction`
        update alert_jobs
        set status = 'processing', locked_at = now(), attempts = attempts + 1
        where id in ${transaction(jobs.map((job) => job.id))}
      `;
    }
    return jobs;
  });
}

export async function processJob(job: ClaimedJob) {
  const contacts = await sql<{ id: string; phone_number_e164: string }[]>`
    select contacts.id, contacts.phone_number_e164
    from trip_contacts
    join contacts on contacts.id = trip_contacts.contact_id
    where trip_contacts.trip_id = ${job.trip_id}
      and case when ${job.stage} = 'early_warning'
        then trip_contacts.receives_early_warning
        else trip_contacts.receives_emergency_alert
      end
  `;
  const attempts = job.attempts + 1;
  const delivered = new Set((job.provider_result ?? []).map(({ contactId }) => contactId));
  let lastError: string | null = contacts.length ? null : "No eligible contacts for this alert";
  for (const contact of contacts) {
    if (delivered.has(contact.id)) continue;
    const claim = await sql`
      update alert_jobs j set locked_at = now() from trips t
      where j.id = ${job.id} and j.status = 'processing' and j.attempts = ${attempts} and t.id = j.trip_id
      returning j.id, t.latest_latitude, t.latest_longitude
    `;
    if (claim.length === 0) return;
    let result: SmsResult;
    try {
      // Refresh the generated map field immediately before each send, including retries.
      const { latest_latitude: lat, latest_longitude: lon } = claim[0];
      const body = lat == null || lon == null ? job.message_body : job.message_body.replace(
        /((?:Current|Latest known) location: )(?:unavailable|https:\/\/maps\.google\.com\/\?q=[-+0-9.e]+,[-+0-9.e]+)(?=\. Trip destination:)/,
        `$1https://maps.google.com/?q=${lat},${lon}`,
      );
      result = await provider.send({ to: contact.phone_number_e164, body });
    } catch (error) {
      lastError = error instanceof Error ? error.message : String(error);
      continue;
    }
    await sql`
      update alert_jobs
      set provider_result = coalesce(provider_result, '[]'::jsonb) || ${sql.json([{ ...result, contactId: contact.id }])}::jsonb
      where id = ${job.id} and status = 'processing' and attempts = ${attempts}
    `;
  }
  const status = lastError === null ? "sent" : !contacts.length || attempts >= 5 ? "failed" : "pending";
  const delaySeconds = Math.min(300, 2 ** attempts * 5);
  await sql`
    update alert_jobs
    set status = ${status}, locked_at = null, last_error = ${lastError},
        sent_at = case when ${status} = 'sent' then now() else null end,
        available_at = now() + (${delaySeconds} * interval '1 second')
    where id = ${job.id} and status = 'processing' and attempts = ${attempts}
  `;
}

export async function runWorkerIteration(
  claim: Claim = claimJobs,
  process: Process = processJob,
) {
  const jobs = await claim();
  if (!jobs.length) return false;
  const results = await Promise.allSettled(jobs.map((job) => process(job)));
  const failure = results.find((result) => result.status === "rejected");
  if (failure) throw failure.reason;
  return true;
}

export async function runWorker(options: {
  signal?: AbortSignal;
  claim?: Claim;
  process?: Process;
  sleep?: Sleep;
  pollMillis?: number;
} = {}) {
  const claim = options.claim ?? claimJobs;
  const process = options.process ?? processJob;
  const sleep = options.sleep ?? wait;
  const pollMillis = options.pollMillis ?? env.WORKER_POLL_MS;
  while (!options.signal?.aborted) {
    try {
      if (await runWorkerIteration(claim, process)) continue;
    } catch (error) {
      console.error("Alert worker iteration failed", error);
    }
    if (!options.signal?.aborted) await sleep(pollMillis);
  }
}

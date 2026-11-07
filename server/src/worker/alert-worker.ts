import { setTimeout as wait } from "node:timers/promises";
import { sql } from "../lib/db";
import { env } from "../lib/env";
import { createSmsProvider } from "../lib/providers";

const provider = createSmsProvider();

export type ClaimedJob = {
  id: string;
  trip_id: string;
  stage: "early_warning" | "emergency";
  message_body: string;
  attempts: number;
};

type Claim = () => Promise<ClaimedJob[]>;
type Process = (job: ClaimedJob) => Promise<void>;
type Sleep = (milliseconds: number) => Promise<void>;

export async function claimJobs() {
  return sql.begin(async (transaction) => {
    await transaction`
      update alert_jobs
      set status = 'pending', locked_at = null
      where status = 'processing' and locked_at < now() - interval '2 minutes'
    `;
    const jobs = await transaction<ClaimedJob[]>`
      select id, trip_id, stage, message_body, attempts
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
  const contacts = await sql<{ phone_number_e164: string }[]>`
    select contacts.phone_number_e164
    from trip_contacts
    join contacts on contacts.id = trip_contacts.contact_id
    where trip_contacts.trip_id = ${job.trip_id}
      and case when ${job.stage} = 'early_warning'
        then trip_contacts.receives_early_warning
        else trip_contacts.receives_emergency_alert
      end
  `;
  try {
    const results = [];
    for (const contact of contacts) {
      results.push(await provider.send({ to: contact.phone_number_e164, body: job.message_body }));
    }
    await sql`
      update alert_jobs set status = 'sent', sent_at = now(), provider_result = ${sql.json(results)}
      where id = ${job.id}
    `;
  } catch (error) {
    const attempts = job.attempts + 1;
    const terminal = attempts >= 5;
    const delaySeconds = Math.min(300, 2 ** attempts * 5);
    await sql`
      update alert_jobs
      set status = ${terminal ? "failed" : "pending"},
          available_at = now() + (${delaySeconds} * interval '1 second'),
          last_error = ${error instanceof Error ? error.message : String(error)}
      where id = ${job.id}
    `;
  }
}

export async function runWorkerIteration(
  claim: Claim = claimJobs,
  process: Process = processJob,
) {
  const jobs = await claim();
  if (!jobs.length) return false;
  await Promise.all(jobs.map((job) => process(job)));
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
    const worked = await runWorkerIteration(claim, process);
    if (!worked) await sleep(pollMillis);
  }
}

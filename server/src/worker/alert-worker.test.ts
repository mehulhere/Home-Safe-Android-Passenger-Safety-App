import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => {
  const transaction = vi.fn();
  const sql = Object.assign(vi.fn(), {
    begin: vi.fn(),
    json: vi.fn((value: unknown) => value),
  });
  return {
    transaction,
    sql,
    send: vi.fn(),
    env: { WORKER_BATCH_SIZE: 20, WORKER_POLL_MS: 1 },
  };
});
vi.mock("../lib/db", () => ({ sql: mocks.sql }));
vi.mock("../lib/env", () => ({ env: mocks.env }));
vi.mock("../lib/providers", () => ({ createSmsProvider: () => ({ send: mocks.send }) }));

import { earlyWarningMessage } from "../lib/messages";
import { claimJobs, processJob, runWorker, runWorkerIteration, type ClaimedJob } from "./alert-worker";

const job: ClaimedJob = {
  id: "job",
  trip_id: "trip",
  stage: "emergency",
  message_body: "Emergency",
  attempts: 0,
  provider_result: null,
};

const first = { id: "one", phone_number_e164: "+14155550100" };
const second = { id: "two", phone_number_e164: "+14155550200" };
const claimed = [{ id: job.id }];

describe("alert worker", () => {
  beforeEach(() => {
    mocks.transaction.mockReset();
    mocks.sql.mockReset();
    mocks.sql.begin.mockReset().mockImplementation(async (callback: (transaction: typeof mocks.transaction) => unknown) => callback(mocks.transaction));
    mocks.sql.json.mockClear();
    mocks.send.mockReset();
  });

  it("releases stale locks, claims pending jobs, and marks them processing atomically", async () => {
    mocks.transaction
      .mockResolvedValueOnce([])
      .mockResolvedValueOnce([job])
      .mockResolvedValueOnce([]);

    await expect(claimJobs()).resolves.toEqual([job]);
    expect(mocks.transaction).toHaveBeenCalledTimes(4);
  });

  it("does not issue a processing update when no jobs are available", async () => {
    mocks.transaction.mockResolvedValueOnce([]).mockResolvedValueOnce([]);
    await expect(claimJobs()).resolves.toEqual([]);
    expect(mocks.transaction).toHaveBeenCalledTimes(2);
  });

  it("sends to every opted-in contact and marks the job sent", async () => {
    mocks.sql
      .mockResolvedValue(claimed)
      .mockResolvedValueOnce([first, second]);
    mocks.send
      .mockResolvedValueOnce({ providerMessageId: "one", status: "accepted" })
      .mockResolvedValueOnce({ providerMessageId: "two", status: "accepted" });

    await processJob(job);

    expect(mocks.send).toHaveBeenCalledTimes(2);
    expect(mocks.sql.json).toHaveBeenNthCalledWith(1, [
      { providerMessageId: "one", status: "accepted", contactId: first.id },
    ]);
    expect(mocks.sql.json).toHaveBeenNthCalledWith(2, [
      { providerMessageId: "two", status: "accepted", contactId: second.id },
    ]);
    expect(mocks.sql.mock.lastCall?.slice(1)).toContain("sent");
  });

  it("refreshes the latest known location in a delayed warning", async () => {
    const input = { passengerName: "Test", destination: "North Station", localTime: "12:00" };
    const message = (point: string) => earlyWarningMessage({ ...input, mapLink: `https://maps.google.com/?q=${point}` });
    mocks.sql.mockResolvedValue([]).mockResolvedValueOnce([first])
      .mockResolvedValueOnce([{ id: job.id, latest_latitude: 1, latest_longitude: 2 }]);
    mocks.send.mockResolvedValueOnce({ providerMessageId: "one", status: "accepted" });

    await processJob({ ...job, stage: "early_warning", attempts: 1, message_body: message("0,0") });

    expect(mocks.send).toHaveBeenCalledWith({ to: first.phone_number_e164, body: message("1,2") });
  });

  it("continues past a failed recipient and skips earlier successes on retry", async () => {
    mocks.sql.mockResolvedValue(claimed).mockResolvedValueOnce([first, second]);
    mocks.send
      .mockRejectedValueOnce(new Error("provider offline for one contact"))
      .mockResolvedValueOnce({ providerMessageId: "second", status: "accepted" });

    await processJob(job);

    expect(mocks.send).toHaveBeenCalledTimes(2);
    const receipts = mocks.sql.json.mock.calls[0][0] as NonNullable<ClaimedJob["provider_result"]>;
    expect(mocks.sql.mock.lastCall?.slice(1)).toContain("pending");
    expect(receipts).toMatchObject([{ contactId: second.id }]);

    mocks.sql.mockResolvedValueOnce([first, second]);
    mocks.send.mockClear().mockResolvedValueOnce({ providerMessageId: "first", status: "accepted" });

    await processJob({ ...job, attempts: 1, provider_result: receipts });

    expect(mocks.send).toHaveBeenCalledOnce();
    expect(mocks.send).toHaveBeenCalledWith({ to: first.phone_number_e164, body: job.message_body });
    expect(mocks.sql.mock.lastCall?.slice(1)).toContain("sent");
  });

  it("never marks an alert sent when nobody can receive it", async () => {
    mocks.sql.mockResolvedValue([]);
    await processJob(job);
    expect(mocks.send).not.toHaveBeenCalled();
    expect(mocks.sql.mock.lastCall?.slice(1)).toContain("failed");
  });

  it("does not send after losing its lease", async () => {
    mocks.sql.mockResolvedValueOnce([first]).mockResolvedValueOnce([]);

    await processJob(job);

    expect(mocks.send).not.toHaveBeenCalled();
  });

  it("requeues provider failures with exponential backoff", async () => {
    mocks.sql.mockResolvedValueOnce([first]).mockResolvedValueOnce(claimed).mockResolvedValueOnce([]);
    mocks.send.mockRejectedValue(new Error("provider offline"));

    await processJob(job);

    const updateValues = mocks.sql.mock.calls[2].slice(1);
    expect(updateValues).toContain("pending");
    expect(updateValues).toContain(10);
    expect(updateValues).toContain("provider offline");
  });

  it("marks the fifth failed attempt terminal and caps backoff", async () => {
    mocks.sql.mockResolvedValueOnce([first]).mockResolvedValueOnce(claimed).mockResolvedValueOnce([]);
    mocks.send.mockRejectedValue("offline");

    await processJob({ ...job, attempts: 4 });

    const updateValues = mocks.sql.mock.calls[2].slice(1);
    expect(updateValues).toContain("failed");
    expect(updateValues).toContain(160);
    expect(updateValues).toContain("offline");
  });

  it("processes a claimed batch and reports whether work was found", async () => {
    const claim = vi.fn().mockResolvedValue([job]);
    const process = vi.fn().mockResolvedValue(undefined);
    await expect(runWorkerIteration(claim, process)).resolves.toBe(true);
    expect(process).toHaveBeenCalledWith(job);

    claim.mockResolvedValue([]);
    await expect(runWorkerIteration(claim, process)).resolves.toBe(false);
  });

  it("sleeps while idle and stops when aborted", async () => {
    const controller = new AbortController();
    const claim = vi.fn().mockResolvedValue([]);
    const sleep = vi.fn().mockImplementation(async () => controller.abort());

    await runWorker({ signal: controller.signal, claim, process: vi.fn(), sleep, pollMillis: 1 });

    expect(claim).toHaveBeenCalledOnce();
    expect(sleep).toHaveBeenCalledWith(1);
  });

  it("accepts an already-aborted signal with production defaults without polling", async () => {
    const controller = new AbortController();
    controller.abort();

    await expect(runWorker({ signal: controller.signal })).resolves.toBeUndefined();

    expect(mocks.sql.begin).not.toHaveBeenCalled();
  });
});

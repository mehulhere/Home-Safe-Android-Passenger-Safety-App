import { randomBytes, randomUUID } from "node:crypto";
import { readdir, readFile } from "node:fs/promises";
import path from "node:path";
import { NextRequest } from "next/server";
import { afterAll, beforeAll, describe, expect, it, vi } from "vitest";
import { POST as registerDevice } from "@/app/api/v1/devices/register/route";
import { POST as createTrip } from "@/app/api/v1/trips/route";
import { GET as readAlert, POST as createAlert } from "@/app/api/v1/trips/[tripId]/alerts/route";
import { POST as presignEvidence } from "@/app/api/v1/trips/[tripId]/evidence/presign/route";
import { POST as recordEvent } from "@/app/api/v1/trips/[tripId]/events/route";
import { sql } from "@/src/lib/db";
import { requireOwnedTrip } from "@/src/lib/trips";
import { claimJobs, processJob } from "@/src/worker/alert-worker";

describe("database-backed safety lifecycle", () => {
  beforeAll(async () => {
    const directory = path.join(process.cwd(), "db", "migrations");
    const files = (await readdir(directory)).filter((file) => file.endsWith(".sql")).sort();
    for (const file of files) {
      const migration = await readFile(path.join(directory, file), "utf8");
      await sql.unsafe(migration);
    }
  });

  afterAll(async () => {
    await sql.end();
  });

  it("persists an idempotent authenticated journey and delivers queued alerts", async () => {
    const registrationBody = {
      installationId: randomUUID(),
      displayName: "Asha's phone",
      registrationToken: randomBytes(32).toString("base64url"),
    };
    const registration = await registerDevice(jsonRequest("/api/v1/devices/register", registrationBody));
    expect(registration.status).toBe(201);
    const device = await registration.json() as { deviceId: string; token: string };
    const retriedRegistration = await registerDevice(jsonRequest("/api/v1/devices/register", registrationBody));
    expect(retriedRegistration.status).toBe(201);
    expect(await retriedRegistration.json()).toEqual(device);

    const storedDevices = await sql<{ id: string; token_hash: string }[]>`
      select id, token_hash from devices where id = ${device.deviceId}
    `;
    expect(storedDevices).toHaveLength(1);
    expect(storedDevices[0].token_hash).not.toBe(device.token);

    const tripBody = {
      clientTripId: randomUUID(),
      passengerName: "Asha",
      destinationLabel: "Home",
      destination: { latitude: 28.6139, longitude: 77.209 },
      encodedPolyline: "abcd",
      countryCode: "IN",
      emergencyNumber: "112",
      contacts: [
        {
          displayName: "Emergency contact",
          phoneNumberE164: "+919876543210",
          receivesEarlyWarning: true,
          receivesEmergencyAlert: true,
        },
        {
          displayName: "Second emergency contact",
          phoneNumberE164: "+919876543211",
          receivesEarlyWarning: false,
          receivesEmergencyAlert: true,
        },
      ],
    };
    const firstTripResponse = await createTrip(authenticatedRequest("/api/v1/trips", device.token, tripBody));
    expect(firstTripResponse.status).toBe(201);
    const trip = await firstTripResponse.json() as { tripId: string; shareToken: string };

    await expect(requireOwnedTrip(trip.tripId, randomUUID())).rejects.toMatchObject({ status: 404 });

    const changedTripResponse = await createTrip(authenticatedRequest("/api/v1/trips", device.token, {
      ...tripBody,
      contacts: [{ ...tripBody.contacts[0], receivesEarlyWarning: false }, tripBody.contacts[1]],
    }));
    expect(changedTripResponse.status).toBe(409);
    const changedDestination = await createTrip(authenticatedRequest("/api/v1/trips", device.token, {
      ...tripBody, destinationLabel: "Work",
    }));
    expect(changedDestination.status).toBe(409);
    const repeatedTripResponse = await createTrip(authenticatedRequest("/api/v1/trips", device.token, tripBody));
    expect(repeatedTripResponse.status).toBe(201);
    for (let attempt = 0; attempt < 32; attempt++) {
      expect((await createTrip(authenticatedRequest("/api/v1/trips", device.token, tripBody))).status).toBe(201);
    }
    expect(await repeatedTripResponse.json()).toEqual(trip);
    expect((await sql`select id from trips where device_id = ${device.deviceId}`)).toHaveLength(1);
    expect(await sql`select receives_early_warning from trip_contacts where trip_id = ${trip.tripId} order by receives_early_warning desc`)
      .toEqual([{ receives_early_warning: true }, { receives_early_warning: false }]);

    // Losing the response after metadata is committed must not allocate a second object.
    const photo = {
      clientEvidenceId: randomUUID(), capturedAt: new Date().toISOString(),
      contentType: "image/jpeg", byteSize: 512, personConfidence: 0.86,
      latitude: 0, longitude: 0,
    };
    const reserve = (body: typeof photo) => presignEvidence(
      authenticatedRequest(`/api/v1/trips/${trip.tripId}/evidence/presign`, device.token, body),
      context(trip.tripId),
    );
    const [first, replay] = await Promise.all([reserve(photo), reserve(photo)]);
    expect(first.status).toBe(201);
    expect(replay.status).toBe(201);
    const { evidenceId, objectKey } = await first.json();
    expect(await replay.json()).toMatchObject({ evidenceId, objectKey });
    expect((await reserve({ ...photo, byteSize: photo.byteSize + 1 })).status).toBe(409);
    expect((await reserve({ ...photo, contentType: "image/webp" })).status).toBe(409);
    expect(await sql`select id, object_key, byte_size from evidence where trip_id = ${trip.tripId}`)
      .toEqual([{ id: evidenceId, object_key: objectKey, byte_size: photo.byteSize }]);

    const unauthorizedEvent = await recordEvent(
      jsonRequest(`/api/v1/trips/${trip.tripId}/events`, eventBody()),
      context(trip.tripId),
    );
    expect(unauthorizedEvent.status).toBe(401);

    const event = eventBody();
    const acceptedEvent = await recordEvent(
      authenticatedRequest(`/api/v1/trips/${trip.tripId}/events`, device.token, event),
      context(trip.tripId),
    );
    const repeatedEvent = await recordEvent(
      authenticatedRequest(`/api/v1/trips/${trip.tripId}/events`, device.token, event),
      context(trip.tripId),
    );
    expect(acceptedEvent.status).toBe(202);
    expect(repeatedEvent.status).toBe(202);
    expect((await sql`select id from safety_events where trip_id = ${trip.tripId}`)).toHaveLength(1);
    const latest = await sql<{ latest_latitude: number; latest_speed_metres_per_second: number }[]>`
      select latest_latitude, latest_speed_metres_per_second from trips where id = ${trip.tripId}
    `;
    expect(latest[0]).toMatchObject({ latest_latitude: 28.62, latest_speed_metres_per_second: 11.5 });

    const { batteryPercent, speedMetresPerSecond, ...newerEvent } = eventBody();
    const eventPath = `/api/v1/trips/${trip.tripId}/events`;
    const newer = await recordEvent(authenticatedRequest(eventPath, device.token, {
      ...newerEvent, occurredAt: "2026-08-17T16:32:00.000Z", latitude: 28.64,
    }), context(trip.tripId));
    expect(newer.status).toBe(202);
    const delayed = await recordEvent(authenticatedRequest(eventPath, device.token, {
      ...eventBody(), occurredAt: "2026-08-17T16:31:00.000Z", latitude: 28.63,
    }), context(trip.tripId));
    expect(delayed.status).toBe(202);
    const retry = await recordEvent(authenticatedRequest(eventPath, device.token, {
      ...event, occurredAt: "2026-08-17T16:33:00.000Z", latitude: 28.65,
    }), context(trip.tripId));
    expect(retry.status).toBe(202);
    const latestAfterRetry = await sql`
      select latest_latitude, latest_speed_metres_per_second from trips where id = ${trip.tripId}
    `;
    expect(latestAfterRetry[0]).toMatchObject({ latest_latitude: 28.64, latest_speed_metres_per_second: null });
    expect((await sql`select id from safety_events where trip_id = ${trip.tripId}`)).toHaveLength(3);

    const alertBody = {
      stage: "early_warning",
      idempotencyKey: `${trip.tripId}:early-warning`,
      latitude: 28.62,
      longitude: 77.21,
      localTime: "10:00 PM IST",
    };
    const firstAlert = await createAlert(
      authenticatedRequest(`/api/v1/trips/${trip.tripId}/alerts`, device.token, alertBody),
      context(trip.tripId),
    );
    const duplicateAlert = await createAlert(
      authenticatedRequest(`/api/v1/trips/${trip.tripId}/alerts`, device.token, alertBody),
      context(trip.tripId),
    );
    expect(await firstAlert.json()).toEqual({ accepted: true, duplicate: false });
    expect(await duplicateAlert.json()).toEqual({ accepted: true, duplicate: true });

    const jobStatus = async (key: string) => {
      const request = new NextRequest(`https://test/api/v1/trips/${trip.tripId}/alerts?idempotencyKey=${encodeURIComponent(key)}`, {
        headers: { Authorization: `Bearer ${device.token}` },
      });
      const response = await readAlert(request, context(trip.tripId));
      expect(response.status).toBe(200);
      return response.json();
    };
    expect(await jobStatus(alertBody.idempotencyKey)).toEqual({ status: "pending" });
    const jobs = await claimJobs();
    expect(jobs).toHaveLength(1);
    expect(await jobStatus(alertBody.idempotencyKey)).toEqual({ status: "processing" });
    expect(jobs[0].message_body).toContain("Asha");
    expect(jobs[0].message_body).toContain("Trip destination: Home.");
    expect(jobs[0].message_body).toContain("q=28.64,77.21");
    await recordEvent(authenticatedRequest(eventPath, device.token, {
      ...eventBody(), occurredAt: "2026-08-17T16:34:00.000Z", latitude: 28.66,
    }), context(trip.tripId));
    const consoleSpy = vi.spyOn(console, "info").mockImplementation(() => undefined);
    await processJob(jobs[0]);
    expect(consoleSpy).toHaveBeenCalledOnce();
    expect(consoleSpy.mock.calls[0][1]).toMatchObject({ to: "+919876543210" });
    expect(consoleSpy.mock.calls[0][1].body).toContain("q=28.66,77.21");
    consoleSpy.mockRestore();

    const sentJobs = await sql<{ status: string; attempts: number; provider_result: unknown }[]>`
      select status, attempts, provider_result from alert_jobs where trip_id = ${trip.tripId}
    `;
    expect(sentJobs).toHaveLength(1);
    expect(await jobStatus(alertBody.idempotencyKey)).toEqual({ status: "sent" });
    expect(sentJobs[0]).toMatchObject({ status: "sent", attempts: 1 });
    expect(sentJobs[0].provider_result).toEqual([
      expect.objectContaining({
        status: "sent", contactId: expect.any(String), providerMessageId: expect.stringMatching(/^console-/),
      }),
    ]);

    const manual = await createAlert(authenticatedRequest(`/api/v1/trips/${trip.tripId}/alerts`, device.token, {
      stage: "emergency",
      idempotencyKey: `${trip.tripId}:emergency`,
      localTime: "10:05 PM IST",
      manual: true,
    }), context(trip.tripId));
    expect(manual.status).toBe(202);
    const [emergencyJob] = await claimJobs();
    expect(emergencyJob.message_body).toContain("Asha requested help");
    expect(emergencyJob.message_body).toContain("q=28.66,77.21");
    const partialSend = vi.spyOn(console, "info").mockImplementation((_prefix, request) => {
      if (request?.to === "+919876543211") throw new Error("test provider temporarily unavailable");
    });
    try {
      await processJob(emergencyJob);
      expect(partialSend).toHaveBeenCalledTimes(2);
      const [pending] = await sql`select status, provider_result from alert_jobs where id = ${emergencyJob.id}`;
      expect(pending.status).toBe("pending");
      expect(pending.provider_result).toHaveLength(1);

      await sql`update alert_jobs set available_at = now() where id = ${emergencyJob.id}`;
      const [retryJob] = await claimJobs();
      partialSend.mockReset().mockImplementation(() => undefined);
      await processJob(retryJob);
      expect(partialSend).toHaveBeenCalledOnce();
      expect(partialSend.mock.calls[0][1]).toMatchObject({ to: "+919876543211" });
      const [delivered] = await sql`select status, attempts, provider_result from alert_jobs where id = ${emergencyJob.id}`;
      expect(delivered).toMatchObject({ status: "sent", attempts: 2 });
      expect(delivered.provider_result).toHaveLength(2);
    } finally {
      partialSend.mockRestore();
    }

    // Each confirmed SOS has its own ID. Replaying either request must never send it twice.
    const sends = vi.spyOn(console, "info").mockImplementation(() => undefined);
    try {
      for (const latitude of [28.67, 28.68]) {
        const idempotencyKey = `${tripBody.clientTripId}:emergency:manual:${randomUUID()}`;
        const submit = () => createAlert(authenticatedRequest("/alerts", device.token, {
          stage: "emergency", manual: true, idempotencyKey, localTime: "10:08 PM IST",
          latitude, longitude: 77.21,
          locationAt: latitude === 28.67 ? "2026-08-17T16:36:00.000Z" : "2026-08-17T16:37:00.000Z",
        }), context(trip.tripId));
        expect(await (await submit()).json()).toEqual({ accepted: true, duplicate: false });
        const batch = await claimJobs();
        expect(batch).toHaveLength(1);
        sends.mockClear();
        await processJob(batch[0]);
        expect(sends).toHaveBeenCalledTimes(2);
        for (const [, request] of sends.mock.calls) {
          expect(request.body).toContain(`q=${latitude},77.21`);
          expect(request.body).toContain("Home Safe EMERGENCY");
        }
        expect(await (await submit()).json()).toEqual({ accepted: true, duplicate: true });
        expect(await jobStatus(idempotencyKey)).toEqual({ status: "sent" });
        expect(await claimJobs()).toHaveLength(0);
      }
    } finally {
      sends.mockRestore();
    }

    // Transport retries of the same warning must not consume the emergency budget.
    for (let i = 0; i < 14; i++) {
      const duplicate = await createAlert(authenticatedRequest("/alerts", device.token, alertBody), context(trip.tripId));
      expect(duplicate.status).toBe(202);
    }
    // Simulate a final claim interrupted after one recipient was recorded.
    const [interrupted] = await sql`update alert_jobs set status = 'processing', attempts = 5,
      locked_at = now() - interval '3 minutes', provider_result = provider_result - 1, sent_at = null
      where id = ${emergencyJob.id} returning provider_result`;
    expect(interrupted.provider_result).toHaveLength(1);
    expect(await claimJobs()).toHaveLength(0);
    expect(await jobStatus(`${trip.tripId}:emergency`)).toEqual({ status: "failed" });
    const requeued = await createAlert(authenticatedRequest("/alerts", device.token, {
      stage: "emergency", idempotencyKey: `${trip.tripId}:emergency`, localTime: "10:10 PM IST",
      latitude: 28.7, longitude: 77.1, locationAt: "2026-08-17T16:40:00.000Z",
    }), context(trip.tripId));
    expect(requeued.status).toBe(202);
    expect((await claimJobs())[0]).toMatchObject({
      id: emergencyJob.id, attempts: 0, provider_result: interrupted.provider_result,
    });
    expect(await claimJobs()).toHaveLength(0);
    await sql`update alert_jobs set locked_at = now() - interval '3 minutes' where id = ${emergencyJob.id}`;
    expect((await claimJobs())[0]).toMatchObject({
      id: emergencyJob.id, attempts: 1, provider_result: interrupted.provider_result,
    });
    const [reclaimed] = await sql`select status, attempts, locked_at from alert_jobs where id = ${emergencyJob.id}`;
    expect(reclaimed).toMatchObject({ status: "processing", attempts: 2, locked_at: expect.any(Date) });
    expect((await sql`select latest_latitude from trips where id = ${trip.tripId}`)[0].latest_latitude).toBe(28.7);

    await recordEvent(authenticatedRequest(eventPath, device.token, {
      ...eventBody(), occurredAt: new Date(Date.now() + 86_400_000).toISOString(), latitude: 30,
    }), context(trip.tripId));
    expect((await sql`select latest_latitude from trips where id = ${trip.tripId}`)[0].latest_latitude).toBe(28.7);
    await sql`update trips set latest_location_at = now() + interval '1 day' where id = ${trip.tripId}`;
    await recordEvent(authenticatedRequest(eventPath, device.token, {
      ...eventBody(), occurredAt: new Date().toISOString(), latitude: 31,
    }), context(trip.tripId));
    expect((await sql`select latest_latitude from trips where id = ${trip.tripId}`)[0].latest_latitude).toBe(31);
    await sql`update devices set revoked_at = now() where id = ${device.deviceId}`;
    const revokedRegistration = await registerDevice(jsonRequest("/api/v1/devices/register", registrationBody));
    expect(revokedRegistration.status).toBe(409);
    const revokedDevice = await recordEvent(authenticatedRequest(eventPath, device.token, eventBody()), context(trip.tripId));
    expect(revokedDevice.status).toBe(401);
  });
});

function eventBody() {
  return {
    clientEventId: randomUUID(),
    type: "route_deviation_confirmed",
    occurredAt: "2026-08-17T16:30:00.000Z",
    latitude: 28.62,
    longitude: 77.21,
    accuracyMetres: 8,
    speedMetresPerSecond: 11.5,
    batteryPercent: 72,
    metadata: { distanceFromRouteMetres: "164" },
  };
}

function authenticatedRequest(pathname: string, token: string, body: unknown) {
  return jsonRequest(pathname, body, { Authorization: `Bearer ${token}` });
}

function jsonRequest(pathname: string, body: unknown, headers?: HeadersInit) {
  return new NextRequest(`https://routeguard.test${pathname}`, {
    method: "POST",
    headers: { "Content-Type": "application/json", ...headers },
    body: JSON.stringify(body),
  });
}

function context(tripId: string) {
  return { params: Promise.resolve({ tripId }) };
}

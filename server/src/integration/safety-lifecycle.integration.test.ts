import { randomBytes, randomUUID } from "node:crypto";
import { readdir, readFile } from "node:fs/promises";
import path from "node:path";
import { NextRequest } from "next/server";
import { afterAll, beforeAll, describe, expect, it, vi } from "vitest";
import { POST as registerDevice } from "@/app/api/v1/devices/register/route";
import { POST as createTrip } from "@/app/api/v1/trips/route";
import { POST as createAlert } from "@/app/api/v1/trips/[tripId]/alerts/route";
import { POST as recordEvent } from "@/app/api/v1/trips/[tripId]/events/route";
import { sql } from "@/src/lib/db";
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

    const repeatedTripResponse = await createTrip(authenticatedRequest("/api/v1/trips", device.token, {
      ...tripBody,
      contacts: [{ ...tripBody.contacts[0], receivesEarlyWarning: false }],
    }));
    expect(repeatedTripResponse.status).toBe(201);
    expect(await repeatedTripResponse.json()).toEqual(trip);
    expect((await sql`select id from trips where device_id = ${device.deviceId}`)).toHaveLength(1);
    expect(await sql`select receives_early_warning from trip_contacts where trip_id = ${trip.tripId} order by receives_early_warning desc`)
      .toEqual([{ receives_early_warning: true }, { receives_early_warning: false }]);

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

    const jobs = await claimJobs();
    expect(jobs).toHaveLength(1);
    expect(jobs[0].message_body).toContain("Asha");
    expect(jobs[0].message_body).toContain("Home");
    const consoleSpy = vi.spyOn(console, "info").mockImplementation(() => undefined);
    await processJob(jobs[0]);
    expect(consoleSpy).toHaveBeenCalledOnce();
    expect(consoleSpy.mock.calls[0][1]).toMatchObject({ to: "+919876543210" });
    consoleSpy.mockRestore();

    const sentJobs = await sql<{ status: string; attempts: number; provider_result: unknown }[]>`
      select status, attempts, provider_result from alert_jobs where trip_id = ${trip.tripId}
    `;
    expect(sentJobs).toHaveLength(1);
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
    expect(emergencyJob.message_body).toContain("location: unavailable");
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

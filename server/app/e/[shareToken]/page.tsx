import { Suspense } from "react";
import LiveLocation from "./LiveLocation";
import { notFound } from "next/navigation";
import { sql } from "@/src/lib/db";
import { uploadedEvidenceUrl } from "@/src/lib/storage";

export const dynamic = "force-dynamic";

export default async function EvidencePage({ params }: { params: Promise<{ shareToken: string }> }) {
  const { shareToken } = await params;
  const trips = await sql<{
    id: string;
    passenger_name: string;
    destination_label: string;
    latest_latitude: number | null;
    latest_longitude: number | null;
    latest_location_at: Date | null;
  }[]>`
    select id, passenger_name, destination_label, latest_latitude, latest_longitude, latest_location_at
    from trips where share_token = ${shareToken} limit 1
  `;
  if (!trips[0]) notFound();
  const trip = trips[0];
  return (
    <main>
      <section className="card">
        <div className="eyebrow">Protected trip</div>
        <h1>{trip.passenger_name}</h1>
        <p>Destination: {trip.destination_label}</p>
        <LiveLocation key={shareToken} shareToken={shareToken} initial={{
          latest_latitude: trip.latest_latitude,
          latest_longitude: trip.latest_longitude,
          latest_location_at: trip.latest_location_at?.toISOString() ?? null,
        }} />
        <h2>Incident evidence</h2>
        <Suspense fallback={<p>Checking incident photos…</p>}>
          <IncidentPhotos tripId={trip.id} />
        </Suspense>
        <p>This capability link is private. Do not forward it unless the passenger needs help.</p>
      </section>
    </main>
  );
}

type Photo = { id: string; object_key: string; byte_size: number; captured_at: Date; person_confidence: number };

async function IncidentPhotos({ tripId }: { tripId: string }) {
  // Count verified photos, not upload reservations. Keep storage concurrency bounded.
  const evidence: (Photo & { imageUrl: string })[] = [];
  let unavailable = false;
  let offset = 0;
  while (evidence.length < 100) {
    const rows = await sql<Photo[]>`
      select id, object_key, byte_size, captured_at, person_confidence
      from evidence where trip_id = ${tripId}
      order by captured_at desc, id desc limit 100 offset ${offset}
    `;
    for (let i = 0; i < rows.length && evidence.length < 100; i += 12) {
      const batch = rows.slice(i, i + 12);
      const urls = await Promise.all(batch.map(row => uploadedEvidenceUrl(row.object_key, row.byte_size)));
      for (const [index, imageUrl] of urls.entries()) {
        if (!imageUrl) unavailable = true;
        else if (evidence.length < 100) evidence.push({ ...batch[index], imageUrl });
      }
    }
    if (rows.length < 100) break;
    offset += rows.length;
  }
  return (
    <>
      {unavailable && <p>Some photos are still uploading or unavailable. Refresh to check again.</p>}
      {evidence.length ? (
        <div className="evidence-grid">
          {evidence.map((item) => (
            <figure key={item.id}>
              {/* Presigned object URLs are short-lived and cannot use Next image optimization. */}
              <img src={item.imageUrl} alt={"Incident evidence captured at " + item.captured_at.toISOString()} />
              <figcaption>
                {item.captured_at.toLocaleString()} · person confidence {Math.round(item.person_confidence * 100)}%
              </figcaption>
            </figure>
          ))}
        </div>
      ) : !unavailable && <p>No person-positive incident photos have uploaded yet.</p>}
    </>
  );
}

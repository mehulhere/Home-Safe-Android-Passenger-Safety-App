import { notFound } from "next/navigation";
import { sql } from "@/src/lib/db";
import { createEvidenceReadUrl } from "@/src/lib/storage";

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
  const tripId = trip.id;
  const evidenceRows = await sql<{ id: string; object_key: string; captured_at: Date; person_confidence: number }[]>`
    select id, object_key, captured_at, person_confidence
    from evidence
    where trip_id = ${tripId}
    order by captured_at desc
    limit 100
  `;
  const evidence = await Promise.all(evidenceRows.map(async (item) => ({
    ...item,
    imageUrl: await createEvidenceReadUrl(item.object_key),
  })));
  return (
    <main>
      <section className="card">
        <div className="eyebrow">Protected trip</div>
        <h1>{trip.passenger_name}</h1>
        <p>Destination: {trip.destination_label}</p>
        {trip.latest_latitude !== null && trip.latest_longitude !== null ? (
          <p>
            Latest location: <a href={`https://maps.google.com/?q=${trip.latest_latitude},${trip.latest_longitude}`}>Open map</a>
          </p>
        ) : <p>No location update has been uploaded yet.</p>}
        {trip.latest_location_at && <p>Location recorded: {trip.latest_location_at.toISOString()}</p>}
        <h2>Incident evidence</h2>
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
        ) : <p>No person-positive incident photos have uploaded yet.</p>}
        <p>This capability link is private. Do not forward it unless the passenger needs help.</p>
      </section>
    </main>
  );
}

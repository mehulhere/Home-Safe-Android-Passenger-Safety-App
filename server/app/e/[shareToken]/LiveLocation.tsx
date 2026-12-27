"use client";

import { useEffect, useState } from "react";

type Position = {
  latest_latitude: number | null;
  latest_longitude: number | null;
  latest_location_at: string | null;
};

export default function LiveLocation({ initial, shareToken }: { initial: Position; shareToken: string }) {
  const [position, setPosition] = useState(initial);
  const [offline, setOffline] = useState(false);
  useEffect(() => {
    let stopped = false;
    let request: AbortController | undefined;
    async function refresh() {
      if (document.hidden || request) return;
      request = new AbortController();
      const timeout = setTimeout(() => request?.abort(), 8000);
      try {
        const response = await fetch(`/e/${encodeURIComponent(shareToken)}/location`, {
          cache: "no-store", signal: request.signal,
        });
        if (!response.ok) throw new Error("Location update unavailable");
        const next: Position = await response.json();
        if (!stopped) {
          setPosition(next);
          setOffline(false);
        }
      } catch {
        if (!stopped) setOffline(true);
      } finally {
        clearTimeout(timeout);
        request = undefined;
      }
    }
    const timer = setInterval(refresh, 10_000);
    document.addEventListener("visibilitychange", refresh);
    return () => {
      stopped = true;
      request?.abort();
      clearInterval(timer);
      document.removeEventListener("visibilitychange", refresh);
    };
  }, [shareToken]);

  return (
    <div aria-live="polite">
      {position.latest_latitude !== null && position.latest_longitude !== null ? (
        <p>Latest location: <a rel="noreferrer" href={`https://maps.google.com/?q=${position.latest_latitude},${position.latest_longitude}`}>Open map</a></p>
      ) : <p>No location update has been uploaded yet.</p>}
      {position.latest_location_at && <p>Location recorded: {position.latest_location_at}</p>}
      {offline && <p>Live updates unavailable. The last location may be out of date. Retrying…</p>}
    </div>
  );
}

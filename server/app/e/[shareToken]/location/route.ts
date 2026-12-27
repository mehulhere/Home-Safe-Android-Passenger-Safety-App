import { sql } from "@/src/lib/db";

export async function GET(_request: Request, { params }: { params: Promise<{ shareToken: string }> }) {
  const { shareToken } = await params;
  const [position] = await sql`
    select latest_latitude, latest_longitude, latest_location_at
    from trips where share_token = ${shareToken} limit 1
  `;
  return Response.json(position ?? null, {
    status: position ? 200 : 404,
    headers: { "Cache-Control": "private, no-store" },
  });
}

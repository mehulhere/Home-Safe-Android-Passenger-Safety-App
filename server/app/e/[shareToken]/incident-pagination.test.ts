import { renderToReadableStream } from "react-dom/server";
import { expect, it, vi } from "vitest";
import EvidencePage from "./page";

const mocks = vi.hoisted(() => ({ sql: vi.fn(), url: vi.fn() }));
vi.mock("@/src/lib/db", () => ({ sql: mocks.sql }));
vi.mock("@/src/lib/storage", () => ({ uploadedEvidenceUrl: mocks.url }));

it.each(["insert", "delete"])("keeps tied captures in order across a concurrent %s", async (change) => {
  const timestamp = "2026-01-01 12:00:00.123456+00";
  const photos = Array.from({ length: 101 }, (_, i) => ({
    id: String(201 - i), object_key: String(201 - i), byte_size: 12,
    captured_at: new Date(timestamp), captured_text: timestamp, person_confidence: 1,
  }));
  mocks.sql.mockResolvedValueOnce([{ id: "trip" }]).mockImplementation(
    (sql: TemplateStringsArray, ...args: unknown[]) => {
      expect(sql.join("?")).toContain("(captured_at, id) <");
      expect(sql.join("?")).toContain("order by captured_at desc, id desc");
      const cursor = args.at(-1);
      if (cursor) expect(args).toContain(timestamp);
      return photos.filter(row => !cursor || row.id < String(cursor)).slice(0, 100);
    },
  );
  mocks.url.mockImplementation((key: string) => {
    if (key === "201") {
      if (change === "insert") photos.unshift({ ...photos[0], id: "202", object_key: "202" });
      else photos.shift();
      return null;
    }
    return "/photo/" + key;
  });
  const page = await EvidencePage({ params: Promise.resolve({ shareToken: "fixture" }) });
  const stream = await renderToReadableStream(page);
  await stream.allReady;
  const html = await new Response(stream).text();
  expect(html).toContain("UTC");
  expect([...html.matchAll(/<img [^>]*src="\/photo\/(\d+)"/g)].map(match => Number(match[1])))
    .toEqual(Array.from({ length: 100 }, (_, index) => 200 - index));
});

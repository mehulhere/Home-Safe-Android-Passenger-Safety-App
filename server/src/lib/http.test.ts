import { NextResponse } from "next/server";
import { z } from "zod";
import { describe, expect, it, vi } from "vitest";
import { AuthError, handleRouteError, jsonError, readJson } from "./http";

describe("HTTP error handling", () => {
  it("parses JSON bodies and identifies malformed JSON as a client error", async () => {
    await expect(readJson(new Request("https://test", { method: "POST", body: '{"ok":true}' })))
      .resolves.toEqual({ ok: true });
    await expect(readJson(new Request("https://test", { method: "POST", body: '{' })))
      .rejects.toMatchObject({ status: 400, message: "Malformed JSON body" });
  });

  it("serializes explicit errors and details", async () => {
    const response = jsonError("Nope", 409, { reason: "duplicate" });
    expect(response).toBeInstanceOf(NextResponse);
    expect(response.status).toBe(409);
    expect(await response.json()).toEqual({ error: "Nope", details: { reason: "duplicate" } });
  });

  it("maps validation errors to 400", async () => {
    const error = z.object({ id: z.string().uuid() }).safeParse({ id: "bad" }).error!;
    const response = handleRouteError(error);
    expect(response.status).toBe(400);
    expect((await response.json()).error).toBe("Invalid request");
  });

  it("preserves authentication and not-found statuses", async () => {
    const response = handleRouteError(new AuthError("Trip not found", 404));
    expect(response.status).toBe(404);
    expect(await response.json()).toEqual({ error: "Trip not found" });
  });

  it("hides unexpected errors and logs them", async () => {
    const log = vi.spyOn(console, "error").mockImplementation(() => undefined);
    const response = handleRouteError(new Error("database credentials"));
    expect(response.status).toBe(500);
    expect(await response.json()).toEqual({ error: "Internal server error" });
    expect(log).toHaveBeenCalledOnce();
    log.mockRestore();
  });
});

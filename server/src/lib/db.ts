import postgres from "postgres";
import { env } from "./env";

const globalForDb = globalThis as unknown as { routeGuardSql?: ReturnType<typeof postgres> };

export const sql = globalForDb.routeGuardSql ?? postgres(env.DATABASE_URL, {
  max: env.DATABASE_POOL_MAX,
  idle_timeout: 20,
  connect_timeout: 10,
  prepare: false,
});

if (process.env.NODE_ENV !== "production") {
  globalForDb.routeGuardSql = sql;
}


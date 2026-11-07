import { readdir, readFile } from "node:fs/promises";
import path from "node:path";
import { sql } from "./lib/db";

async function migrate() {
  await sql`
    create table if not exists schema_migrations (
      name text primary key,
      applied_at timestamptz not null default now()
    )
  `;
  const directory = path.join(process.cwd(), "db", "migrations");
  const files = (await readdir(directory)).filter((name) => name.endsWith(".sql")).sort();
  for (const file of files) {
    const exists = await sql`select 1 from schema_migrations where name = ${file}`;
    if (exists.length) continue;
    const contents = await readFile(path.join(directory, file), "utf8");
    await sql.begin(async (transaction) => {
      await transaction.unsafe(contents);
      await transaction`insert into schema_migrations (name) values (${file})`;
    });
    console.info(`Applied ${file}`);
  }
  await sql.end();
}

migrate().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});


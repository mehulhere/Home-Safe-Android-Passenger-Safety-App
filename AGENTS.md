# Home Safe engineering guide

Use only Astra 6.3 (`gpt-6.3-astra`) for every delegated task, including routine checks, builds and tests. If Astra 6.3 is unavailable, keep the work in the main agent. Do not substitute another model.

Read the [overview](README.md), [system design](docs/HLD.md) and relevant [implementation contract](docs/LLD.md). Check the actual branch before relying on an architectural description. Keep the Home Safe name in passenger-facing copy and preserve existing RouteGuard identifiers used by builds and stored data.

## Change ownership

- Keep route monitoring, alarm timing and stop authentication on Android. Follow a location sample from the foreground service to the state transition, screen, notification and queued work. Distinguish location loss from a confirmed departure.
- Follow server changes through request validation, installation and trip ownership, PostgreSQL writes, worker retries and the contact's viewer. Review the Android caller before changing a payload or status code.
- For a cross-layer change, trace the incident end to end. Independent reviewers can exercise synthetic GPS traces and server fixtures in parallel. Give one owner responsibility for shared API contracts and the integrated diff.
- Check behavior when the app is backgrounded, the process is recreated, connectivity returns or a request is delivered twice. Keep automatic escalation separate from a deliberate repeat SOS. Distinguish opening a dialer, queuing an alert, provider acceptance and actual receipt.

## Validation and privacy

- From `android/`, start with `./gradlew :app:testDebugUnitTest`. Use `:app:lintDebug` and `:app:assembleDebug` for manifest, resource and integration changes. Exercise changed interactions in an emulator and report which permissions, network and location states were simulated.
- From `server/`, run `npm test` and `npm run typecheck` for server changes. Use `npm run test:integration` with isolated test services for persistence, queue and storage behavior. Check the [package scripts](server/package.json) for prerequisites.
- Use fictional contacts, mock location data, private test storage and fake SMS providers. Never call an emergency number, notify a real contact or upload personal evidence as a test. Keep coordinates, photos, bearer tokens, share links, signing material and local settings out of commits and reports.
- Check the staged paths and outgoing commits before publishing. Describe which guarantees were exercised locally and which still depend on a real device, provider or deployment.

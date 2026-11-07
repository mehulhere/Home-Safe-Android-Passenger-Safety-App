import { runWorker } from "./alert-worker";

console.info("RouteGuard SMS worker started");
runWorker().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});

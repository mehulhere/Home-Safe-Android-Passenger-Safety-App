import { runWorker } from "./alert-worker";

console.info("Home Safe SMS worker started");
runWorker().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});

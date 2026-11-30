// Unit test for the "gone quiet" check-in logic. Run with:
//   node --experimental-strip-types web/dashboard/e2e/checkin.test.ts
import { checkIn, QUIET_AFTER_MIN } from "../src/lib/format.ts";

let failed = 0;
const check = (cond: boolean, msg: string) => {
  console.log((cond ? "PASS  " : "FAIL  ") + msg);
  if (!cond) failed++;
};

const now = Date.now();
const agoISO = (mins: number) => new Date(now - mins * 60_000).toISOString();
const paired = new Date(now - 60 * 60_000).toISOString();

check(checkIn(agoISO(2), paired, now).quiet === false, "2 min since check-in: not quiet");
check(checkIn(agoISO(QUIET_AFTER_MIN - 1), paired, now).quiet === false, "just under threshold: not quiet");
check(checkIn(agoISO(QUIET_AFTER_MIN + 1), paired, now).quiet === true, "just over threshold: quiet");
check(checkIn(agoISO(130), paired, now).quiet === true, "130 min (today's gap): quiet");
check(checkIn(null, paired, now).quiet === false, "never checked in: not quiet (that's a setup state, not an alert)");
check(checkIn(agoISO(200), null, now).quiet === false, "not paired yet: not quiet");
check(checkIn(agoISO(130), paired, now).sinceLabel === "2 h 10 min", "sinceLabel reads in plain language");

console.log("\n" + (failed ? `=== CHECK-IN UNIT FAILED (${failed}) ===` : "=== CHECK-IN UNIT PASSED ==="));
process.exit(failed ? 1 : 0);

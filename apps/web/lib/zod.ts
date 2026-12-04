import { z } from "zod";

/**
 * The app's only entry to zod (ESLint enforces it). Zod 4 probes `new Function("")` to decide
 * whether to JIT-compile object parsers; under the CSP (no 'unsafe-eval') that probe is reported
 * as a violation. The interpreted parser is plenty fast for form validation, so JIT is off before
 * any schema runs. Kept out of the shared providers so portal pages do not download zod.
 */
z.config({ jitless: true });

export { z };

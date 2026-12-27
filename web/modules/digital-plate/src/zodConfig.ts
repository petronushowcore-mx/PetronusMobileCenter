import { z } from 'zod'

// The production CSP has no 'unsafe-eval'. zod's JIT probes `new Function`, which the browser reports as a CSP
// violation even though zod catches it; jitless skips the probe (validation is identical, only the fast path is off).
z.config({ jitless: true })

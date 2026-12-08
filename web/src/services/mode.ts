/**
 * `npm run demo` runs the browser-only demonstration. Anything else is the real
 * application. Vite replaces this at build time, so a live build contains no
 * simulation code.
 */
export const isDemo = import.meta.env.MODE === 'demo'

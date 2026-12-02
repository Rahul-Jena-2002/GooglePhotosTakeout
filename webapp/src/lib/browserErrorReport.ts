import type { ErrorEvent } from '@sentry/astro';

const errorTypes = new Set(['Error', 'TypeError', 'ReferenceError', 'SyntaxError', 'RangeError', 'URIError', 'EvalError']);

export function minimizeBrowserError(event: ErrorEvent): ErrorEvent {
  const values = event.exception?.values?.map(error => {
    const frames = error.stacktrace?.frames?.flatMap(frame => {
      if (!frame.filename || typeof window === 'undefined') return [];
      try {
        const url = new URL(frame.filename, window.location.origin);
        if (url.origin !== window.location.origin || !/^\/_astro\/[a-z0-9_.-]+\.m?js$/i.test(url.pathname)) return [];
        return [{ filename: url.origin + url.pathname, lineno: frame.lineno, colno: frame.colno, in_app: true }];
      } catch {
        return [];
      }
    });
    return {
      type: error.type && errorTypes.has(error.type) ? error.type : 'Error',
      value: 'Browser error',
      stacktrace: frames?.length ? { frames } : undefined,
    };
  });

  return {
    type: event.type,
    event_id: event.event_id,
    timestamp: event.timestamp,
    platform: event.platform,
    release: event.release,
    environment: event.environment,
    level: event.level,
    ...(values?.length ? { exception: { values } } : { message: 'Browser error' }),
  };
}

import type { APIRoute } from 'astro';
import { env } from 'cloudflare:workers';
import { submitFeedback } from '../../lib/api/submitFeedback';

export const prerender = false;

export const POST: APIRoute = async ({ request }) => {
  const response = await submitFeedback(request, {
    useEmulators: import.meta.env.DEV,
    limiter: env.FEEDBACK_RATE_LIMIT,
    apiKey: import.meta.env.PUBLIC_FIREBASE_API_KEY,
    projectId: import.meta.env.PUBLIC_FIREBASE_PROJECT_ID,
    serviceAccountJson: env.FIREBASE_SERVICE_ACCOUNT,
  });
  response.headers.set('Cache-Control', 'no-store');
  return response;
};

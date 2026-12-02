import * as Sentry from "@sentry/astro";
import { minimizeBrowserError } from "./src/lib/browserErrorReport.ts";

const isLocalhost = typeof window !== "undefined" && (window.location.hostname === "localhost" || window.location.hostname === "127.0.0.1");
const dsn = import.meta.env.PUBLIC_SENTRY_DSN;

if (import.meta.env.PROD && !isLocalhost && dsn) {
  Sentry.init({
    dsn,
    sendDefaultPii: false,
    sendClientReports: false,
    integrations: (defaults) => defaults.filter(({ name }) => name !== "BrowserSession" && name !== "Breadcrumbs"),
    beforeSend: minimizeBrowserError,
  });
}


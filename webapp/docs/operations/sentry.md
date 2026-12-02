# Sentry error reporting

The website initializes browser error reporting through `sentry.client.config.js`. Set `PUBLIC_SENTRY_DSN` at build time to enable it in production. Local development and builds without a DSN leave reporting off. If you enable reporting, the deployed Content Security Policy must allow connections to the configured Sentry ingestion origin.

The error filter keeps basic event metadata and same-origin application script locations. It removes raw exception text, request details, account fields, and breadcrumbs. Browser sessions and client reports are disabled. The Cloudflare Worker does not initialize Sentry. Public builds contain no source maps.

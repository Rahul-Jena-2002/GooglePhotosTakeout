import type { APIRoute } from "astro";
import { fetchAffiliatePage, isAllowedAffiliateFetchUrl } from "../../lib/api/affiliateUrl";
import { authorizeAdminRequest } from "../../lib/api/adminAuthorization";
import { hasCrossOriginHeader, jsonResponse, readJsonObject } from "../../lib/api/apiResponse";
import { checkClientRateLimit } from "../../lib/api/clientRateLimit";
import { env } from "cloudflare:workers";

export const prerender = false;

function decodeHtmlEntities(str: string): string {
  return str
    .replace(/&amp;/g, "&")
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">")
    .replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'")
    .replace(/&#x27;/g, "'")
    .replace(/&#x2F;/g, "/")
    .replace(/&nbsp;/g, " ")
    .trim();
}

function cleanTitle(rawTitle: string): string {
  return decodeHtmlEntities(rawTitle)
    .replace(/\s*:\s*Amazon\.[a-z.]+/i, "")
    .replace(/\s*\|\s*Amazon\.[a-z.]+/i, "")
    .replace(/\s*\|\s*Flipkart\.[a-z.]+/i, "")
    .replace(/\s*-\s*Buy\s+.*Online\s+at\s+Best\s+Prices.*$/i, "")
    .replace(/\s*\|\s*Best\s+Price.*$/i, "")
    .trim();
}

function extractAsin(urlStr: string): string | null {
  // Pattern 1: /dp/B0XXXXXXXX or /gp/product/B0XXXXXXXX or /d/B0XXXXXXXX
  const dpMatch = urlStr.match(/(?:\/dp\/|\/gp\/product\/|\/d\/|\/product\/|link\.amazon\/)([A-Z0-9]{10})/i);
  if (dpMatch?.[1]) return dpMatch[1].toUpperCase();

  // Pattern 2: ASIN query param or standalone 10-char B0 code
  const asinMatch = urlStr.match(/[?&]asin=([A-Z0-9]{10})/i) || urlStr.match(/\b(B0[A-Z0-9]{8})\b/i);
  if (asinMatch?.[1]) return asinMatch[1].toUpperCase();

  return null;
}

function extractSlugTitle(urlStr: string): string | null {
  try {
    const parsed = new URL(urlStr);
    const pathParts = parsed.pathname.split("/").filter(Boolean);
    for (const part of pathParts) {
      if (
        part.length > 5 &&
        !part.match(/^(dp|gp|product|d|ref|b|s|tag)$/i) &&
        !part.match(/^[A-Z0-9]{10}$/i)
      ) {
        return part
          .replace(/[-_+]/g, " ")
          .replace(/\b\w/g, (c) => c.toUpperCase())
          .trim();
      }
    }
  } catch (_) {}
  return null;
}

async function handleExtract(request: Request) {
  if (hasCrossOriginHeader(request)) {
    return jsonResponse(403, { success: false, error: "Cross-origin extraction is not supported." });
  }
  const mediaType = request.headers.get("Content-Type")?.split(";", 1)[0].trim().toLowerCase();
  if (mediaType !== "application/json") {
    return jsonResponse(415, { success: false, error: "Extraction requests must use JSON." });
  }
  if (!request.headers.has("Authorization")) {
    return jsonResponse(401, { success: false, error: "Sign in as an administrator to extract product details." });
  }
  if (import.meta.env.PROD) {
    const status = await checkClientRateLimit(request, env.AFFILIATE_RATE_LIMIT);
    if (status !== 200) {
      const response = jsonResponse(status, {
        success: false,
        error: status === 429 ? "Too many product lookups. Try again shortly." : "Product lookup is temporarily unavailable.",
      });
      if (status === 429) response.headers.set("Retry-After", "60");
      return response;
    }
  }
  const apiKey = String((env as any)?.PUBLIC_FIREBASE_API_KEY || import.meta.env.PUBLIC_FIREBASE_API_KEY || '');
  const useEmulators = import.meta.env.DEV && import.meta.env.PUBLIC_FIREBASE_USE_LIVE !== 'true';
  const authorization = await authorizeAdminRequest(request, apiKey, useEmulators);
  if (authorization !== 200) {
    return new Response(JSON.stringify({ success: false, error: authorization === 503 ? 'Authorization service unavailable.' : 'Access denied.' }), {
      status: authorization, headers: { 'Content-Type': 'application/json' }
    });
  }
  try {
    let body;
    try {
      body = await readJsonObject(request, 16 * 1024);
    } catch (error) {
      return error instanceof RangeError
        ? jsonResponse(413, { success: false, error: "Request body too large" })
        : jsonResponse(400, { success: false, error: "Invalid JSON body" });
    }
    let rawUrl = typeof body.url === "string" ? body.url.trim() : "";

    if (!rawUrl) {
      return new Response(JSON.stringify({ success: false, error: "URL is required" }), {
        status: 400,
        headers: { "Content-Type": "application/json" },
      });
    }

    if (!rawUrl.startsWith("http://") && !rawUrl.startsWith("https://")) {
      rawUrl = `https://${rawUrl}`;
    }

    let parsedUrl: URL;
    try {
      parsedUrl = new URL(rawUrl);
    } catch {
      return new Response(JSON.stringify({ success: false, error: "Invalid URL provided" }), {
        status: 400,
        headers: { "Content-Type": "application/json" },
      });
    }

    if (!isAllowedAffiliateFetchUrl(parsedUrl)) {
      return new Response(JSON.stringify({ success: false, error: "Auto-extraction supports selected Amazon and Flipkart HTTPS links. Enter other product details manually." }), {
        status: 400,
        headers: { "Content-Type": "application/json" },
      });
    }

    const { response, finalUrl } = await fetchAffiliatePage(parsedUrl);

    // Check for Amazon ASIN
    const asin = extractAsin(finalUrl) || extractAsin(rawUrl);
    const asinImageUrl = asin ? `https://m.media-amazon.com/images/P/${asin}.01._SCLZZZZZZZ_SX500_.jpg` : "";
    const slugTitle = extractSlugTitle(finalUrl) || extractSlugTitle(rawUrl);

    let title = "";
    let description = "";
    let imageUrl = asinImageUrl || "";

    // Attempt page fetch for rich metadata
    try {
      if (response.ok && response.body) {
        const reader = response.body.getReader();
        const decoder = new TextDecoder();
        let html = "";
        let bytesRead = 0;
        try {
          while (bytesRead < 1024 * 1024) {
            const chunk = await reader.read();
            if (chunk.done) break;
            const remaining = 1024 * 1024 - bytesRead;
            bytesRead += chunk.value.byteLength;
            html += decoder.decode(chunk.value.subarray(0, remaining), { stream: true });
          }
        } finally {
          try { await reader.cancel(); } finally { reader.releaseLock(); }
        }

        // 1. Image extraction
        const ogImageMatch =
          html.match(/<meta[^>]+(?:property|name)=["'](?:og:image|twitter:image|og:image:url)["'][^>]+content=["']([^"']+)["']/i) ||
          html.match(/<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["'](?:og:image|twitter:image|og:image:url)["']/i);
        if (ogImageMatch?.[1]) {
          imageUrl = ogImageMatch[1].trim();
        }

        // Amazon landing image detection fallback
        if (!imageUrl || imageUrl === asinImageUrl) {
          const amazonLandingMatch =
            html.match(/data-old-hires=["']([^"']+)["']/i) ||
            html.match(/id=["']landingImage["'][^>]+src=["']([^"']+)["']/i) ||
            html.match(/id=["']imgBlkFront["'][^>]+src=["']([^"']+)["']/i) ||
            html.match(/"large":"(https:\/\/[^"]+\.jpg)"/i);
          if (amazonLandingMatch?.[1]) {
            imageUrl = amazonLandingMatch[1].trim();
          }
        }

        // JSON-LD fallback for schema product image
        if (!imageUrl || imageUrl === asinImageUrl) {
          const jsonLdMatch = html.match(/<script type=["']application\/ld\+json["']>([^<]+)<\/script>/i);
          if (jsonLdMatch?.[1]) {
            try {
              const parsedLd = JSON.parse(jsonLdMatch[1]);
              if (parsedLd.image) {
                const img = Array.isArray(parsedLd.image) ? parsedLd.image[0] : (typeof parsedLd.image === "string" ? parsedLd.image : parsedLd.image.url || "");
                if (img) imageUrl = img;
              }
            } catch {}
          }
        }

        // 2. Title extraction
        const ogTitleMatch =
          html.match(/<meta[^>]+(?:property|name)=["'](?:og:title|twitter:title)["'][^>]+content=["']([^"']+)["']/i) ||
          html.match(/<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["'](?:og:title|twitter:title)["']/i);
        if (ogTitleMatch?.[1]) {
          title = cleanTitle(ogTitleMatch[1]);
        } else {
          const titleTagMatch = html.match(/<title[^>]*>([^<]+)<\/title>/i);
          if (titleTagMatch?.[1]) {
            title = cleanTitle(titleTagMatch[1]);
          }
        }

        // Amazon specific title selector fallback
        if (!title || title.length < 5) {
          const amzTitleMatch = html.match(/id=["']productTitle["'][^>]*>([^<]+)<\/span>/i);
          if (amzTitleMatch?.[1]) {
            title = cleanTitle(amzTitleMatch[1]);
          }
        }

        // 3. Description extraction
        const ogDescMatch =
          html.match(/<meta[^>]+(?:property|name)=["'](?:og:description|twitter:description|description)["'][^>]+content=["']([^"']+)["']/i) ||
          html.match(/<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["'](?:og:description|twitter:description|description)["']/i);
        if (ogDescMatch?.[1]) {
          description = decodeHtmlEntities(ogDescMatch[1]);
        }
      } else {
        await response.body?.cancel();
      }
    } catch (_) {
      // Scrape was blocked or timed out
    }

    // Resolve final fallbacks
    if (!title && slugTitle) {
      title = slugTitle;
    }
    if (!imageUrl && asinImageUrl) {
      imageUrl = asinImageUrl;
    }

    // Resolve relative image URLs against finalUrl and enforce https: scheme only
    if (imageUrl) {
      try {
        const resolved = new URL(imageUrl, finalUrl || parsedUrl.origin);
        imageUrl = resolved.protocol === "https:" ? resolved.toString() : "";
      } catch {
        imageUrl = "";
      }
    }

    return new Response(
      JSON.stringify({
        success: true,
        title: title || slugTitle || parsedUrl.hostname,
        description,
        imageUrl: imageUrl || asinImageUrl || null,
        domain: parsedUrl.hostname,
        asin: asin || null,
      }),
      {
        status: 200,
        headers: { "Content-Type": "application/json" },
      }
    );
  } catch {
    return jsonResponse(502, { success: false, error: "Could not fetch details from the retailer." });
  }
}

export const POST: APIRoute = async ({ request }) => {
  const response = await handleExtract(request);
  response.headers.set("Cache-Control", "no-store");
  return response;
};

export const GET: APIRoute = () => new Response(null, {
  status: 405,
  headers: { Allow: "POST", "Cache-Control": "no-store" },
});

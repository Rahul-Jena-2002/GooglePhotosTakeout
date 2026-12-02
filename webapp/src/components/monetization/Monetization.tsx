import { useEffect, useState, useRef } from "react";
import { AdEmbedFrame } from "./AdEmbedFrame";
import { getAdSenseSlot } from "../../services/monetization/adsenseSlot";
import { getMonetizationContent } from "../../services/monetization/monetizationEngine";
import type { MonetizationResponse, ResolvedMonetizationItem } from "../../services/monetization/types";
import { useAuth } from "../../contexts/AuthContext";
import { auth } from "../../firebase";
import type { User } from "firebase/auth";
import { ExternalLink } from "lucide-react";
import { detectAdBlock } from "../../services/monetization/AdBlockDetector";
import { readCachedUserProfile } from "../../lib/cachedUserProfile";

import { isSafeAdImageUrl, isSafeExternalUrl } from "../../lib/safeExternalUrl";

export interface MonetizationProps {
  placement: string;
  layout?: "auto" | "horizontal" | "vertical" | "square" | "compact";
  className?: string;
  preview?: boolean;
}

function isValidExternalDestination(url?: string): boolean {
  return isSafeExternalUrl(url);
}

export default function Monetization({
  placement,
  layout = "auto",
  className = "",
  preview = false,
}: MonetizationProps) {
  const [data, setData] = useState<MonetizationResponse | null>(null);
  const [loading, setLoading] = useState(false);

  const { userData: contextUserData } = useAuth();
  const [localUserData, setLocalUserData] = useState<any>(null);

  // Sync auth state for static / client island pages
  useEffect(() => {
    if (contextUserData) {
      setLocalUserData(contextUserData);
      return;
    }

    const loadLocal = () => setLocalUserData(readCachedUserProfile());

    loadLocal();
    if (!auth) {
      window.addEventListener("storage", loadLocal);
      window.addEventListener("takeoutfix_user_sync", loadLocal);
      return () => {
        window.removeEventListener("storage", loadLocal);
        window.removeEventListener("takeoutfix_user_sync", loadLocal);
      };
    }
    const unsub = auth.onAuthStateChanged((u: User | null) => {
      if (u) loadLocal();
      else setLocalUserData(null);
    });

    window.addEventListener("storage", loadLocal);
    window.addEventListener("takeoutfix_user_sync", loadLocal);

    return () => {
      unsub();
      window.removeEventListener("storage", loadLocal);
      window.removeEventListener("takeoutfix_user_sync", loadLocal);
    };
  }, [contextUserData]);

  const activeUser = contextUserData || localUserData;
  const userPlan = activeUser?.plan || "free";
  const supportWithAds = !!activeUser?.supportWithAds;

  // Fetch monetization content for this placement
  useEffect(() => {
    let mounted = true;
    setData(null);
    setLoading(true);

    getMonetizationContent(placement, {
      preview,
      userPlan,
      supportWithAds,
    })
      .then((res) => {
        if (mounted) {
          setData(res);
          setLoading(false);
        }
      })
      .catch((err) => {
        console.warn("[Monetization] Error loading placement:", placement, err);
        if (mounted) setLoading(false);
      });

    return () => {
      mounted = false;
    };
  }, [placement, preview, userPlan, supportWithAds]);

  // Universal 15-second rotation cycle listener: smoothly swap ads without flicker or loader
  useEffect(() => {
    let mounted = true;

    const handleAdRotate = () => {
      getMonetizationContent(placement, {
        preview,
        userPlan,
        supportWithAds,
      })
        .then((res) => {
          if (mounted) {
            setData(res);
          }
        })
        .catch((err) => {
          console.warn("[Monetization] Error rotating placement:", placement, err);
        });
    };

    window.addEventListener("takeoutfix_ad_rotate", handleAdRotate);
    return () => {
      mounted = false;
      window.removeEventListener("takeoutfix_ad_rotate", handleAdRotate);
    };
  }, [placement, preview, userPlan, supportWithAds]);

  const [adUnavailable, setAdUnavailable] = useState(false);
  const [secondaryAdUnavailable, setSecondaryAdUnavailable] = useState(false);
  const [affiliateUnavailable, setAffiliateUnavailable] = useState(false);
  const [unavailableItemIds, setUnavailableItemIds] = useState<Set<string>>(new Set());

  useEffect(() => {
    setAdUnavailable(false);
    setSecondaryAdUnavailable(false);
    setAffiliateUnavailable(false);
    setUnavailableItemIds(new Set());
  }, [data]);

  const handleItemUnavailable = (itemId: string) => {
    setUnavailableItemIds((prev) => new Set(prev).add(itemId));
  };

  if (loading && preview) {
    return (
      <div
        role="status"
        className={`w-full py-2 text-center text-xs text-muted-foreground ${className}`}
      >
        Loading preview…
      </div>
    );
  }

  if (!data || !data.enabled || data.empty) {
    return null; // Gracefully collapse when disabled, exempt, or empty
  }

  const isAffiliateValid = (item?: ResolvedMonetizationItem | null): boolean =>
    Boolean(item && isValidExternalDestination(item.destinationUrl));

  const isAdValid = (item?: ResolvedMonetizationItem | null): boolean => {
    if (!item) return false;
    if (!item.adType || item.adType === "NATIVE" || item.adType === "IFRAME" || item.adType === "IMAGE") {
      return isValidExternalDestination(item.destinationUrl);
    }
    return true;
  };

  const effectiveAd =
    !adUnavailable && isAdValid(data.ad) ? data.ad : null;
  const effectiveSecondaryAd =
    !secondaryAdUnavailable && isAdValid(data.secondaryAd)
      ? data.secondaryAd
      : null;
  const effectiveAffiliate =
    !affiliateUnavailable && isAffiliateValid(data.affiliate) ? data.affiliate : null;
  const effectiveSecondaryAffiliate =
    isAffiliateValid(data.secondaryAffiliate) && data.secondaryAffiliate?.id !== effectiveAffiliate?.id
      ? data.secondaryAffiliate
      : null;

  const rawItems = data.items || [];
  // Dynamic replacement: if an ad is blocked/unfilled, swap with its dynamic fallback affiliate item from Monetization
  const effectiveItems = rawItems
    .map((it) => {
      if (it.type === "AD" && unavailableItemIds.has(it.id)) {
        if (it.fallbackItem && isAffiliateValid(it.fallbackItem)) {
          return it.fallbackItem;
        }
        return null;
      }
      return it.type === "AD" ? (isAdValid(it) ? it : null) : (isAffiliateValid(it) ? it : null);
    })
    .filter(Boolean) as ResolvedMonetizationItem[];

  // If both ads and affiliates are missing or empty, gracefully collapse banner entirely to prevent whitespace
  if (!effectiveAd && !effectiveSecondaryAd && !effectiveAffiliate && effectiveItems.length === 0) {
    return null;
  }

  const isCompact = layout === "compact";
  const isVertical = layout === "vertical" || isCompact;
  const adOpacity = data.adOpacity ?? 80;
  const adSize = data.adSize ?? "small";

  return (
    <div
      style={{ opacity: `var(--ad-opacity, ${adOpacity / 100})` }}
      className={`w-full mx-auto overflow-hidden hover:!opacity-100 transition-opacity duration-200 ${
        isVertical
          ? "rounded-lg border border-border bg-card p-2"
          : "my-2 rounded-lg border border-border bg-card p-2.5"
      } ${className}`}
    >
      {isVertical ? (
        // Vertical mode (Sidebar / Gutter): Divide into 2 ads inside single card if both exist
        effectiveAd && effectiveSecondaryAd ? (
          <div className="grid grid-cols-2 divide-x divide-zinc-200/80 dark:divide-white/10">
            <div className="pr-2 flex flex-col justify-center">
              <AdUnitItem
                key={`${effectiveAd.id}-primary`}
                item={effectiveAd}
                preview={preview}
                isCompact={isCompact}
                adSize={adSize}
                onUnavailable={() => setAdUnavailable(true)}
              />
            </div>
            <div className="pl-2 flex flex-col justify-center">
              <AdUnitItem
                key={`${effectiveSecondaryAd.id}-secondary`}
                item={effectiveSecondaryAd}
                preview={preview}
                isCompact={isCompact}
                adSize={adSize}
                onUnavailable={() => setSecondaryAdUnavailable(true)}
              />
            </div>
          </div>
        ) : effectiveAd ? (
          <AdUnitItem
            key={effectiveAd.id}
            item={effectiveAd}
            preview={preview}
            isCompact={isCompact}
            adSize={adSize}
            onUnavailable={() => setAdUnavailable(true)}
          />
        ) : effectiveSecondaryAd ? (
          <AdUnitItem
            key={effectiveSecondaryAd.id}
            item={effectiveSecondaryAd}
            preview={preview}
            isCompact={isCompact}
            adSize={adSize}
            onUnavailable={() => setSecondaryAdUnavailable(true)}
          />
        ) : effectiveAffiliate ? (
          <AffiliateCardItem
            key={effectiveAffiliate.id}
            item={effectiveAffiliate}
            isVertical={true}
            isCompact={isCompact}
            adSize={adSize}
            onUnavailable={() => setAffiliateUnavailable(true)}
          />
        ) : null
      ) : effectiveItems.length >= 4 ? (
        // Divide by 4: Side-by-side with dynamic affiliate fallback on unfilled/blocked slots
        <div className="grid grid-cols-2 md:grid-cols-4 gap-2 sm:gap-3 divide-y sm:divide-y-0 sm:divide-x divide-dashed divide-zinc-200 dark:divide-zinc-800">
          {effectiveItems.slice(0, 4).map((item, idx) => (
            <div key={item.id} className={`${idx > 0 ? "sm:pl-3" : ""} flex flex-col justify-between overflow-hidden`}>
              {item.type === "AD" ? (
                <AdUnitItem
                  item={item}
                  preview={preview}
                  isCompact={false}
                  adSize="medium"
                  onUnavailable={() => handleItemUnavailable(item.id)}
                />
              ) : (
                <AffiliateCardItem
                  item={item}
                  fullWidth={false}
                  isVertical={false}
                  isCompact={false}
                  adSize="medium"
                  onUnavailable={() => handleItemUnavailable(item.id)}
                />
              )}
            </div>
          ))}
        </div>
      ) : effectiveItems.length === 3 ? (
        // Divide by 3: 3 items side-by-side
        <div className="grid grid-cols-3 gap-2 sm:gap-3 divide-x divide-dashed divide-zinc-200 dark:divide-zinc-800">
          {effectiveItems.slice(0, 3).map((item, idx) => (
            <div key={item.id} className={`${idx > 0 ? "pl-2 sm:pl-3" : ""} flex flex-col justify-between overflow-hidden`}>
              {item.type === "AD" ? (
                <AdUnitItem
                  item={item}
                  preview={preview}
                  isCompact={false}
                  adSize="medium"
                  onUnavailable={() => handleItemUnavailable(item.id)}
                />
              ) : (
                <AffiliateCardItem
                  item={item}
                  fullWidth={false}
                  isVertical={false}
                  isCompact={false}
                  adSize="medium"
                  onUnavailable={() => handleItemUnavailable(item.id)}
                />
              )}
            </div>
          ))}
        </div>
      ) : effectiveItems.length === 2 ? (
        // Divide by 2: 2 items side-by-side
        <div className="grid grid-cols-1 sm:grid-cols-2 gap-3 divide-y sm:divide-y-0 sm:divide-x divide-dashed divide-zinc-200 dark:divide-zinc-800">
          {effectiveItems.slice(0, 2).map((item, idx) => (
            <div key={item.id} className={`${idx > 0 ? "sm:pl-3" : ""} flex flex-col justify-between overflow-hidden`}>
              {item.type === "AD" ? (
                <AdUnitItem
                  item={item}
                  preview={preview}
                  isCompact={false}
                  adSize="medium"
                  onUnavailable={() => handleItemUnavailable(item.id)}
                />
              ) : (
                <AffiliateCardItem
                  item={item}
                  fullWidth={false}
                  isVertical={false}
                  isCompact={false}
                  adSize="medium"
                  onUnavailable={() => handleItemUnavailable(item.id)}
                />
              )}
            </div>
          ))}
        </div>
      ) : effectiveItems.length === 1 ? (
        <div className="w-full">
          {effectiveItems[0].type === "AD" ? (
            <AdUnitItem
              item={effectiveItems[0]}
              preview={preview}
              isCompact={false}
              adSize="medium"
              onUnavailable={() => handleItemUnavailable(effectiveItems[0].id)}
            />
          ) : (
            <AffiliateCardItem
              item={effectiveItems[0]}
              fullWidth={true}
              isVertical={false}
              isCompact={false}
              adSize="medium"
              onUnavailable={() => handleItemUnavailable(effectiveItems[0].id)}
            />
          )}
        </div>
      ) : effectiveAd && effectiveSecondaryAd ? (
        <div className="grid grid-cols-1 md:grid-cols-2 gap-3 divide-y md:divide-y-0 md:divide-x divide-dashed divide-zinc-200 dark:divide-zinc-800">
          <div className="flex flex-col justify-between">
            <AdUnitItem
              key={effectiveAd.id}
              item={effectiveAd}
              preview={preview}
              isCompact={isCompact}
              adSize={adSize}
              onUnavailable={() => setAdUnavailable(true)}
            />
          </div>
          <div className="pt-3 md:pt-0 md:pl-3 flex flex-col justify-between">
            <AdUnitItem
              key={effectiveSecondaryAd.id}
              item={effectiveSecondaryAd}
              preview={preview}
              isCompact={isCompact}
              adSize={adSize}
              onUnavailable={() => setSecondaryAdUnavailable(true)}
            />
          </div>
        </div>
      ) : effectiveAd ? (
        // Mode = ADS_ONLY or single ad fallback
        <AdUnitItem
          key={effectiveAd.id}
          item={effectiveAd}
          fullWidth
          preview={preview}
          isCompact={isCompact}
          adSize={adSize}
          onUnavailable={() => setAdUnavailable(true)}
        />
      ) : effectiveAffiliate && effectiveSecondaryAffiliate ? (
        <div className="grid grid-cols-1 md:grid-cols-2 gap-3 divide-y md:divide-y-0 md:divide-x divide-dashed divide-zinc-200 dark:divide-zinc-800">
          <div className="flex flex-col justify-between">
            <AffiliateCardItem
              key={effectiveAffiliate.id}
              item={effectiveAffiliate}
              isVertical={false}
              isCompact={isCompact}
              adSize={adSize}
              onUnavailable={() => setAffiliateUnavailable(true)}
            />
          </div>
          <div className="pt-3 md:pt-0 md:pl-3 flex flex-col justify-between">
            <AffiliateCardItem
              key={effectiveSecondaryAffiliate.id}
              item={effectiveSecondaryAffiliate}
              isVertical={false}
              isCompact={isCompact}
              adSize={adSize}
            />
          </div>
        </div>
      ) : effectiveAffiliate ? (
        <AffiliateCardItem
          key={effectiveAffiliate.id}
          item={effectiveAffiliate}
          fullWidth
          isVertical={false}
          isCompact={isCompact}
          adSize={adSize}
          onUnavailable={() => setAffiliateUnavailable(true)}
        />
      ) : null}
    </div>
  );
}

// ─── Subcomponent: Affiliate Item Renderer ──────────────────────────────────
function AffiliateCardItem({
  item,
  fullWidth = false,
  isVertical = false,
  isCompact = false,
  adSize = "small",
  onUnavailable,
}: {
  item: ResolvedMonetizationItem;
  fullWidth?: boolean;
  isVertical?: boolean;
  isCompact?: boolean;
  adSize?: "small" | "medium" | "large";
  onUnavailable?: () => void;
}) {
  const imageUrl = isSafeAdImageUrl(item.imageUrl) ? item.imageUrl : undefined;
  const isInvalid = !isValidExternalDestination(item.destinationUrl);

  // Defensively notify parent only after render phase has committed
  useEffect(() => {
    if (isInvalid) {
      onUnavailable?.();
    }
  }, [isInvalid, onUnavailable]);

  if (isInvalid) {
    return null;
  }

  if (isCompact) {
    return (
      <div className="flex flex-col gap-1.5 text-left w-full group">
        {/* Compact Header Tag */}
        <div className="flex items-center justify-between gap-1">
          <span className="text-xs font-medium text-muted-foreground">
            Sponsored
          </span>
        </div>

        {/* Compact Body: Thumbnail + Info */}
        <div className="flex items-center gap-2.5">
          {imageUrl && (
            <a
              href={item.destinationUrl || "#"}
              target={item.isExternal ? "_blank" : undefined}
              rel={item.isExternal ? "noopener noreferrer nofollow" : undefined}
              className="block shrink-0 w-12 h-12 rounded-lg overflow-hidden bg-white dark:bg-zinc-800 border border-zinc-200/60 dark:border-zinc-700 p-0.5"
            >
              <img
                src={imageUrl} referrerPolicy="no-referrer"
                alt={item.title || "Product"}
                className="w-full h-full object-contain"
                loading="lazy"
                onError={(e) => {
                  (e.currentTarget as HTMLElement).style.display = "none";
                }}
              />
            </a>
          )}

          <div className="flex-1 min-w-0">
            <h4 className="text-xs font-bold text-zinc-900 dark:text-zinc-100 truncate group-hover:text-blue-500 transition-colors">
              {item.title}
            </h4>
            {item.description && (
              <p className="text-[10px] text-zinc-500 dark:text-zinc-400 line-clamp-1 leading-tight mt-0.5">
                {item.description}
              </p>
            )}
            <div className="mt-1">
              <a
                href={item.destinationUrl || "#"}
                target={item.isExternal ? "_blank" : undefined}
                rel={item.isExternal ? "noopener noreferrer nofollow" : undefined}
                className="inline-flex items-center gap-1 text-[10.5px] font-semibold text-blue-600 dark:text-blue-400 hover:underline"
              >
                <span>{item.ctaText || "Shop on Amazon"}</span>
                <ExternalLink className="w-2.5 h-2.5" />
              </a>
            </div>
          </div>
        </div>
      </div>
    );
  }

  if (isVertical) {
    const visualHeight = adSize === "large" ? "h-20" : adSize === "medium" ? "h-16" : "h-14";

    return (
      <div className="flex flex-col h-full justify-between gap-1.5 text-left w-full group">
        {/* Header Tag */}
        <div className="flex items-center justify-between gap-1">
          <span className="text-xs font-medium text-muted-foreground">
            Sponsored
          </span>
        </div>

        {/* Product Visual - Sleek, low-height compact thumbnail */}
        {imageUrl && (
          <a
            href={item.destinationUrl || "#"}
            target={item.isExternal ? "_blank" : undefined}
            rel={item.isExternal ? "noopener noreferrer nofollow" : undefined}
            className="block w-full overflow-hidden rounded-lg bg-white dark:bg-zinc-800/50 border border-zinc-200/60 dark:border-zinc-800 my-0.5 group-hover:border-zinc-300 dark:group-hover:border-zinc-700 transition-colors p-1"
          >
            <img
              src={imageUrl} referrerPolicy="no-referrer"
              alt={item.title || "Product"}
              className={`w-full ${visualHeight} object-contain`}
              loading="lazy"
              onError={(e) => {
                (e.currentTarget as HTMLElement).style.display = "none";
              }}
            />
          </a>
        )}

        {/* Content - 1 line title and 1 line description for minimal height */}
        <div className="space-y-0.5">
          <h4 className="text-[11px] font-bold text-zinc-900 dark:text-zinc-100 tracking-tight line-clamp-1 leading-snug group-hover:text-blue-600 dark:group-hover:text-blue-400 transition-colors">
            {item.title}
          </h4>
          {item.description && (
            <p className="text-[9.5px] text-zinc-500 dark:text-zinc-400 line-clamp-1 leading-tight">
              {item.description}
            </p>
          )}
        </div>

        {/* Action Button - Low profile */}
        <div className="pt-0.5">
          <a
            href={item.destinationUrl || "#"}
            target={item.isExternal ? "_blank" : undefined}
            rel={item.isExternal ? "noopener noreferrer nofollow" : undefined}
            className="btn-monochrome-secondary inline-flex min-h-8 w-full items-center justify-center rounded-md px-2 text-xs font-semibold"
          >
            {item.ctaText || "View on Amazon"}
          </a>
        </div>
      </div>
    );
  }

  return (
    <div className="flex flex-col h-full justify-between gap-3 text-left">
      {/* Header Tag */}
      <div className="flex items-center justify-between gap-2">
        <div className="flex items-center gap-1.5">
          <span className="text-xs font-medium text-muted-foreground">
            Sponsored
          </span>
        </div>
      </div>

      {/* Main Content */}
      <div className={`flex items-start gap-3 ${fullWidth ? "sm:items-center" : ""}`}>
        {imageUrl && (
          <img
            src={imageUrl} referrerPolicy="no-referrer"
            alt={item.title || "Affiliate product"}
            className="w-12 h-12 rounded-lg object-cover border border-zinc-200 dark:border-zinc-800 shrink-0"
            loading="lazy"
          />
        )}

        <div className="space-y-0.5 flex-1 min-w-0">
          <h4 className="text-xs sm:text-sm font-bold text-zinc-900 dark:text-zinc-100 tracking-tight line-clamp-1">
            {item.title}
          </h4>
          <p className="text-[11px] text-zinc-500 dark:text-zinc-400 line-clamp-2 leading-relaxed">
            {item.description}
          </p>
        </div>
      </div>

      {/* CTA Button */}
      <div className="mt-1">
        <a
          href={item.destinationUrl || "#"}
          target={item.isExternal ? "_blank" : undefined}
          rel={item.isExternal ? "noopener noreferrer nofollow" : undefined}
          className="btn-monochrome-secondary inline-flex min-h-8 w-full items-center justify-center rounded-md px-3 text-xs font-semibold sm:w-auto"
        >
          {item.ctaText || "View Deal"}
        </a>
      </div>
    </div>
  );
}

// ─── Subcomponent: Ad Unit Item Renderer ────────────────────────────────────
function AdUnitItem({
  item,
  fullWidth = false,
  onUnavailable,
  preview = false,
  isCompact = false,
}: {
  item: ResolvedMonetizationItem;
  fullWidth?: boolean;
  onUnavailable?: () => void;
  preview?: boolean;
  isCompact?: boolean;
  adSize?: "small" | "medium" | "large";
}) {
  const imageUrl = isSafeAdImageUrl(item.imageUrl) ? item.imageUrl : undefined;
  const adType = item.adType || "NATIVE";
  const embedRef = useRef<HTMLDivElement>(null);

  const isEmbed = adType === "HTML" || adType === "SCRIPT" || adType === "DISPLAY";
  const adSenseSlot = isEmbed ? getAdSenseSlot(item.embedCode) : undefined;
  const isInvalid = !isEmbed && (!isValidExternalDestination(item.destinationUrl) || (adType === "IMAGE" && !isCompact && !imageUrl));

  useEffect(() => {
    if (isInvalid) {
      onUnavailable?.();
    }
  }, [isInvalid, onUnavailable]);

  // Trigger Google AdSense script push for responsive units
  useEffect(() => {
    if (adSenseSlot && embedRef.current?.querySelector('ins.adsbygoogle:not([data-adsbygoogle-status])')) {
      try {
        if (typeof window !== "undefined" && (window as any).adsbygoogle) {
          ((window as any).adsbygoogle = (window as any).adsbygoogle || []).push({});
        }
      } catch (_) {}
    }
  }, [adSenseSlot]);

  // Fallback Engine: Active detection of blocked or unfilled AdSense units
  useEffect(() => {
    if (preview) return; // In admin preview simulation, do not auto-collapse

    if (adType === "HTML" || adType === "SCRIPT" || adType === "DISPLAY") {
      let active = true;
      // 1. Check AdBlocker status
      detectAdBlock().then((blocked) => {
        if (active && blocked) {
          onUnavailable?.();
        }
      }).catch(error => console.warn("Could not check ad availability:", error));

      // 2. Check if embed container or ins tag is unfilled or empty
      const checkAdSenseFilled = (isTimeout = false) => {
        if (!embedRef.current) return;
        const ins = embedRef.current.querySelector("ins.adsbygoogle");
        if (ins) {
          const status = ins.getAttribute("data-ad-status");
          // Google AdSense explicitly tags unfilled slots
          if (status === "unfilled") {
            onUnavailable?.();
            return;
          }
          // Only check for missing iframe on timeout, giving Google AdSense sufficient time to fetch & inject
          if (isTimeout) {
            const hasIframe = !!ins.querySelector("iframe");
            const hasChildren = ins.children.length > 0;
            if (!hasIframe && !hasChildren) {
              onUnavailable?.();
              return;
            }
          }
          const iframe = ins.querySelector("iframe");
          if (iframe) {
            try {
              const src = iframe?.getAttribute("src") || iframe?.src || "";
              if (src.includes("chrome-error") || src.includes("chromewebdata")) {
                onUnavailable?.();
                return;
              }
            } catch (_) {}
          }
        } else if (isTimeout && !embedRef.current.innerHTML.trim()) {
          onUnavailable?.();
        }
      };

      const isLocalhost =
        typeof window !== "undefined" &&
        (window.location.hostname === "localhost" || window.location.hostname === "127.0.0.1");

      // Give AdSense script sufficient time to load from CDN and render (1500ms on localhost, 4500ms in production)
      const timer = setTimeout(() => checkAdSenseFilled(true), isLocalhost ? 1500 : 4500);

      let observer: MutationObserver | null = null;
      if (embedRef.current && typeof MutationObserver !== "undefined") {
        observer = new MutationObserver(() => {
          checkAdSenseFilled(false);
        });
        observer.observe(embedRef.current, {
          attributes: true,
          childList: true,
          subtree: true,
          attributeFilter: ["data-ad-status", "data-adsbygoogle-status", "style"],
        });
      }

      return () => {
        active = false;
        clearTimeout(timer);
        observer?.disconnect();
      };
    }
  }, [adType, preview, onUnavailable]);

  if (isInvalid) return null;

  if (isCompact && !isEmbed) {
    return (
      <div className="flex flex-col gap-1 text-left w-full group">
        <span className="text-xs font-medium text-muted-foreground">Advertisement</span>
        <div className="flex items-center gap-2.5">
          {imageUrl ? (
            <a href={item.destinationUrl || "#"} target="_blank" rel="noopener noreferrer nofollow"
              className="block shrink-0 w-12 h-12 rounded-lg overflow-hidden bg-white dark:bg-zinc-800 border border-zinc-200/60 dark:border-zinc-700 p-0.5">
              <img src={imageUrl} referrerPolicy="no-referrer" alt={item.title || "Ad"} className="w-full h-full object-contain"
                loading="lazy" onError={() => onUnavailable?.()} />
            </a>
          ) : null}
          <div className="flex-1 min-w-0">
            <h4 className="text-xs font-bold text-zinc-900 dark:text-zinc-100 truncate group-hover:text-blue-500 transition-colors">{item.title}</h4>
            <div className="mt-1">
              <a href={item.destinationUrl || "#"} target="_blank" rel="noopener noreferrer nofollow"
                className="inline-flex items-center gap-1 text-[10.5px] font-semibold text-blue-600 dark:text-blue-400 hover:underline">
                <span>{item.ctaText || "Learn More"}</span><ExternalLink className="w-2.5 h-2.5" />
              </a>
            </div>
          </div>
        </div>
      </div>
    );
  }

  // HTML / Script / Embed Unit (e.g. AADS, Google AdSense auto / responsive unit)
  if (adType === "HTML" || adType === "SCRIPT" || adType === "DISPLAY") {
    return (
      <div className="flex flex-col justify-start gap-1 text-left w-full overflow-hidden">
        {item.embedCode ? (
          <div
            ref={embedRef}
            className="w-full overflow-hidden rounded-lg flex items-center justify-center ad-embed-container"
          >
            {adSenseSlot ? (
              <ins
                key={adSenseSlot}
                className="adsbygoogle w-full"
                style={{ display: "block" }}
                data-ad-client="ca-pub-7628736172233995"
                data-ad-slot={adSenseSlot}
                data-ad-format="auto"
                data-full-width-responsive="true"
              />
            ) : (
              <AdEmbedFrame markup={item.embedCode} title={item.title || "Advertisement"} />
            )}
          </div>
        ) : null}
      </div>
    );
  }

  // IFRAME Ad
  if (adType === "IFRAME") {
    return (
      <div className="flex flex-col h-full justify-between gap-2">
        <iframe
          src={item.destinationUrl}
          title={item.title || "Sponsor Ad"}
          className="w-full h-32 border-0 rounded-lg overflow-hidden"
          sandbox="allow-scripts allow-popups"
          referrerPolicy="no-referrer"
          loading="lazy"
          onError={() => onUnavailable?.()}
        />
      </div>
    );
  }

  // IMAGE Banner
  if (adType === "IMAGE") {
    return (
      <div className="flex flex-col h-full justify-between gap-2">
        <div className="flex items-center gap-1.5">
          <span className="text-xs font-medium text-muted-foreground">
            Advertisement
          </span>
        </div>
        <a
          href={item.destinationUrl || "#"}
          target="_blank"
          rel="noopener noreferrer nofollow"
          className="block w-full overflow-hidden rounded-lg group"
        >
          <img
            src={imageUrl} referrerPolicy="no-referrer"
            alt={item.title || "Ad banner"}
            className="w-full object-cover max-h-36 rounded-lg border border-zinc-200 dark:border-zinc-800"
            loading="lazy"
            onError={() => onUnavailable?.()}
          />
        </a>
      </div>
    );
  }

  // NATIVE Ad (Custom external sponsor card only)
  return (
    <div className="flex flex-col h-full justify-between gap-3 text-left">
      <div className="flex items-center gap-1.5">
        <span className="text-xs font-medium text-muted-foreground">
          Sponsored link
        </span>
        {item.providerName && (
          <span className="text-[8px] font-medium uppercase tracking-wider text-zinc-400 dark:text-zinc-500 bg-zinc-100 dark:bg-zinc-900 px-1.5 py-0.5 rounded border border-zinc-200 dark:border-zinc-800">
            {item.providerName}
          </span>
        )}
      </div>

      <div className={`flex items-start gap-3 ${fullWidth ? "sm:items-center" : ""}`}>
        {imageUrl && (
          <img
            src={imageUrl} referrerPolicy="no-referrer"
            alt={item.title || "Ad unit"}
            className="w-12 h-12 rounded-lg object-cover border border-zinc-200 dark:border-zinc-800 shrink-0"
            loading="lazy"
            onError={(e) => {
              (e.currentTarget as HTMLElement).style.display = "none";
            }}
          />
        )}

        <div className="space-y-0.5 flex-1 min-w-0">
          <h4 className="text-xs sm:text-sm font-bold text-zinc-900 dark:text-zinc-100 tracking-tight line-clamp-1">
            {item.title}
          </h4>
          {item.embedCode ? (
            <div
              className="text-[11px] text-zinc-500 dark:text-zinc-400 line-clamp-2 leading-relaxed"
            >
              {item.embedCode}
            </div>
          ) : null}
        </div>
      </div>

      <div className="mt-1">
        <a
          href={item.destinationUrl || "#"}
          target="_blank"
          rel="noopener noreferrer nofollow"
          className="btn-monochrome-secondary inline-flex min-h-8 w-full items-center justify-center rounded-md px-3 text-xs font-semibold sm:w-auto"
        >
          {item.ctaText || "Learn More"}
        </a>
      </div>
    </div>
  );
}

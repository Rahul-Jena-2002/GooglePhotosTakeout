export interface CuratedSeoPage {
  title: string;
  description: string;
  headlineText: string;
  intro: string;
  guide: { href: string; label: string };
}

export const CURATED_SEO_PAGES: Record<string, CuratedSeoPage> = {
  "fix-google-takeout-dates": {
    title: "Fix Google Takeout Dates – Restore Original Photo Dates | TakeoutFix",
    description: "Try restoring available photo dates from matching Google Takeout JSON sidecars using the browser-based TakeoutFix tool.",
    headlineText: "Restore original photo dates from Google Takeout",
    intro: "If exported photos show the wrong date, a matching JSON sidecar may contain the original timestamp. TakeoutFix can use available dates with supported files; check the results and keep your original export.",
    guide: { href: "/guides/restore-photo-metadata", label: "Check which date changed" },
  },
  "google-photos-metadata-fix": {
    title: "Google Photos Metadata Fix – Restore Missing Dates & GPS | TakeoutFix",
    description: "Restore available photo dates and GPS coordinates from matching JSON files in a Google Photos export. TakeoutFix processes selected media in your browser.",
    headlineText: "Restore missing dates and locations in a Google Photos export",
    intro: "If dates or locations appear missing after export, TakeoutFix can try to restore supported information from matching sidecars. Selected media is processed in your browser; results depend on the data available.",
    guide: { href: "/guides/verify-restored-photo-metadata", label: "Verify restored dates and locations" },
  },
  "google-takeout-merger": {
    title: "Match Google Takeout JSON Sidecars with Photos | TakeoutFix",
    description: "Use TakeoutFix to match Google Takeout JSON sidecars with supported photos and videos and restore available dates, GPS, and EXIF metadata in your browser.",
    headlineText: "Match Google Takeout JSON files to your photos",
    intro: "Google Takeout can include companion JSON files alongside your photos. TakeoutFix looks for matching sidecars and writes supported, available metadata to output copies in your browser.",
    guide: { href: "/guides/google-takeout-json-metadata-explained", label: "Learn how Takeout names JSON files" },
  },
  "google-takeout-to-apple-photos": {
    title: "Migrate Google Takeout to Apple Photos | TakeoutFix",
    description: "Prepare a Google Takeout export for Apple Photos and learn why you should check dates and locations after import.",
    headlineText: "Migrate Google Takeout to Apple Photos",
    intro: "Moving from Google Photos to Apple Photos? TakeoutFix can try to restore available metadata before import. Keep your original export and check a sample in Apple Photos, since results can vary.",
    guide: { href: "/guides/how-to-save-takeout-photos-to-hard-drive-nas-cloud#step-5", label: "Follow the Apple Photos import steps" },
  },
  "metadata-fixer": {
    title: "Metadata Fixer – Fix Google Takeout Photo Metadata Online | TakeoutFix",
    description: "Restore available dates, GPS locations, and EXIF metadata from Google Takeout sidecars with this browser-based tool. Your selected media files are processed on your device.",
    headlineText: "The Free Online Metadata Fixer for Google Photos",
    intro: "Looking for a metadata fixer after a Google Takeout export? TakeoutFix can try to restore available dates and locations to supported photos and videos in your browser. Some information may remain unavailable.",
    guide: { href: "/guides/restore-photo-metadata", label: "See which metadata you can recover" },
  },
  "restore-gps-google-takeout": {
    title: "Restore GPS Data from Google Takeout | TakeoutFix",
    description: "Recover missing GPS coordinates from Google Takeout exports. TakeoutFix reads location data from JSON sidecars and restores it to your photo EXIF headers locally.",
    headlineText: "Restore GPS Data from Google Takeout",
    intro: "If a matching JSON sidecar contains usable coordinates, TakeoutFix can try to add them to a supported photo. Check the result in your photo app; missing source locations cannot be reconstructed.",
    guide: { href: "/guides/google-takeout-missing-photo-location", label: "Find out why photo locations are missing" },
  },
  "takeout-fix": {
    title: "TakeoutFix for Google Takeout Photo Metadata | TakeoutFix",
    description: "Understand how TakeoutFix can help with missing photo dates and GPS metadata in a Google Takeout export, and what to check before processing a library.",
    headlineText: "TakeoutFix for Google Takeout Photos",
    intro: "If dates or locations appear missing after a Google Takeout export, the original information may be in a companion JSON sidecar. TakeoutFix can match sidecars to supported media files and write available metadata locally in your browser.",
    guide: { href: "/restore-data", label: "Read the full restore walkthrough" },
  },
  "takeout-fixer": {
    title: "How TakeoutFix Handles Google Takeout Sidecars | TakeoutFix",
    description: "TakeoutFix matches Google Takeout JSON sidecars with supported photos and videos and restores metadata that is present in the export.",
    headlineText: "How TakeoutFix restores Google Takeout metadata",
    intro: "TakeoutFix helps match Google Takeout JSON sidecars to supported photos and videos and restore available metadata in your browser. Keep your original export and verify the output.",
    guide: { href: "/guides/google-takeout-common-errors-fix", label: "Troubleshoot missing matches and restore errors" },
  }
};

import { useId, useRef } from "react";

const captureTime = "2023-06-11T18:01:21Z";
const captureDateLabel = "11 Jun 2023";
const captureTimeLabel = "18:01:21 UTC";
const camera = "Canon EOS 5D Mark IV";
const lens = "150–600 mm";

export default function Compare() {
  const descriptionId = useId();
  const stage = useRef<HTMLDivElement>(null);
  const range = useRef<HTMLInputElement>(null);
  const divider = useRef<HTMLDivElement>(null);
  const handle = useRef<HTMLDivElement>(null);
  const beforeWatermark = useRef<HTMLDivElement>(null);
  const afterWatermark = useRef<HTMLDivElement>(null);

  function show(before: number, animate = false) {
    if (!stage.current || !range.current || !divider.current || !handle.current || !beforeWatermark.current || !afterWatermark.current) return;

    stage.current.classList.toggle("sample-compare-animate", animate);
    beforeWatermark.current.style.clipPath = `inset(0 ${100 - before}% 0 0)`;
    afterWatermark.current.style.clipPath = `inset(0 0 0 ${before}%)`;
    divider.current.style.transform = `translateX(${before}%)`;
    handle.current.style.transform = `translateX(clamp(23px, ${before}%, calc(100% - 23px)))`;
    range.current.value = String(before);
    range.current.setAttribute(
      "aria-valuetext",
      before === 100 ? "Before restore" : before === 0 ? "After restore" : `${Math.round(100 - before)}% after restore`,
    );
  }

  return (
    <figure className="mx-auto w-full max-w-3xl min-w-0 overflow-hidden rounded-xl border border-zinc-200 bg-background text-left dark:border-zinc-800">
      <div ref={stage} className="sample-compare relative isolate aspect-[4/3] min-h-72 w-full overflow-hidden bg-zinc-900">
        <img
          src="/samples/red-squirrel-after.jpg"
          width={1200}
          height={899}
          alt="Red squirrel standing on a branch"
          className="absolute inset-0 h-full w-full object-cover"
          loading="lazy"
          decoding="async"
        />
        <div className="sample-compare-scrim" aria-hidden="true" />
        {[false, true].map(restored => (
          <div key={String(restored)} ref={restored ? afterWatermark : beforeWatermark} aria-hidden="true" className={`sample-compare-watermark sample-compare-${restored ? "after" : "before"}`}>
            <div className="sample-compare-metadata">
              <strong className="block font-semibold">{restored ? "After restore" : "Before restore"}</strong>
              <dl className="mt-1.5 space-y-0.5">
                <div><dt>Location</dt><dd>No GPS data</dd></div>
                <div><dt>Date</dt><dd>{restored ? <time dateTime={captureTime}>{captureDateLabel}</time> : "Missing"}</dd></div>
                <div><dt>Time</dt><dd>{restored ? <time dateTime={captureTime}>{captureTimeLabel}</time> : "Missing"}</dd></div>
                <div><dt>Camera</dt><dd>{restored ? camera : "Missing"}</dd></div>
                <div><dt>Lens</dt><dd>{restored ? lens : "Missing"}</dd></div>
              </dl>
            </div>
          </div>
        ))}
        <div ref={divider} className="sample-compare-line" aria-hidden="true" />
        <div ref={handle} className="sample-compare-handle-track" aria-hidden="true">
          <div className="sample-compare-handle">
            <svg width="22" height="16" viewBox="0 0 22 16" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
              <path d="m7 4-4 4 4 4m8-8 4 4-4 4" />
            </svg>
          </div>
        </div>
        <input
          ref={range}
          className="sample-compare-range"
          type="range"
          min={0}
          max={100}
          step={0.1}
          defaultValue={50}
          aria-label="Compare embedded photo metadata"
          aria-describedby={descriptionId}
          aria-valuetext="50% after restore"
          onInput={(event) => show(event.currentTarget.valueAsNumber)}
          onKeyDown={(event) => {
            const forward = event.key === "ArrowRight" || event.key === "ArrowUp";
            const backward = event.key === "ArrowLeft" || event.key === "ArrowDown";
            if (!forward && !backward) return;
            event.preventDefault();
            show(Math.min(100, Math.max(0, event.currentTarget.valueAsNumber + (forward ? 5 : -5))));
          }}
        />
      </div>
      <figcaption>
        <p id={descriptionId} className="sr-only">
          Before restore, the comparison JPEG has no capture date, time, camera, or lens tags.
          After restore, the capture date is {captureDateLabel} at {captureTimeLabel}. The original camera is {camera} and the lens is {lens}.
          Neither JPEG has GPS data.
        </p>
        <div className="sample-compare-actions grid grid-cols-2 divide-x divide-zinc-200 border-b border-zinc-200 dark:divide-zinc-800 dark:border-zinc-800">
          <button type="button" onClick={event => show(100, event.detail > 0)} className="min-h-11 px-2 py-2 text-sm font-semibold hover:bg-muted focus-visible:outline-offset-[-3px]">Before restore</button>
          <button type="button" onClick={event => show(0, event.detail > 0)} className="min-h-11 px-2 py-2 text-sm font-semibold hover:bg-muted focus-visible:outline-offset-[-3px]">After restore</button>
        </div>
        <div className="space-y-2 px-4 py-4 text-sm text-zinc-700 dark:text-zinc-300 sm:px-6">
          <div className="flex flex-wrap items-center gap-x-5 gap-y-2">
            <a href="/samples/red-squirrel-takeout.zip" download className="btn-monochrome-primary inline-flex min-h-11 items-center rounded-lg px-4 font-semibold">Download squirrel sample ZIP</a>
            <a href="/tool" className="inline-flex min-h-11 items-center font-semibold underline underline-offset-4">Open the restore tool</a>
          </div>
          <p>TakeoutFix restores the sample’s date and time from JSON. The after view displays the original camera and lens tags.</p>
          <details>
            <summary className="w-fit cursor-pointer font-medium">Compare the JPEG files</summary>
            <div className="mt-2 flex flex-wrap gap-x-4 gap-y-2">
              <a href="/samples/red-squirrel-before.jpg" download className="underline underline-offset-4">Download before JPEG</a>
              <a href="/samples/red-squirrel-after.jpg" download className="underline underline-offset-4">Download restored JPEG</a>
            </div>
            <p className="mt-2">Camera and lens tags were removed from the before JPEG for this comparison. The practice ZIP retains those tags and treats the capture time as UTC.</p>
          </details>
          <p><a href="https://commons.wikimedia.org/wiki/File:A_red_squirrel.jpg" className="underline underline-offset-4">A red squirrel by Charlie Marshall</a> · <a href="https://creativecommons.org/licenses/by/2.0/" className="underline underline-offset-4">CC BY 2.0</a> · Resized and adapted.</p>
        </div>
      </figcaption>
    </figure>
  );
}

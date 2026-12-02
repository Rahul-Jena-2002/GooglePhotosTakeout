import { useRef, type RefObject } from "react";
import type { ActiveSession } from "../lib/SessionManager";

type ReportTotals = { scanned: number; matched: number; unmatched: number; exifFailed: number; errors: number };

export class RestoreReportBuffer {
  private chunks: Blob[] = [];
  private lines: string[] = [];

  append(line: string) {
    // Seal batches so large runs retain report bytes without retaining every line as a string.
    if (this.lines.length === 256) {
      this.chunks.push(new Blob([this.lines.join('\r\n'), '\r\n']));
      this.lines = [];
    }
    this.lines.push(line);
  }

  toBlob(header: string, emptyText: string): Blob {
    const hasLines = this.lines.length > 0;
    const parts = header && (hasLines || emptyText) ? [header, '\r\n'] : [header];
    return new Blob([...parts, ...this.chunks, hasLines ? this.lines.join('\r\n') : emptyText], { type: 'text/plain' });
  }

  clear() {
    this.chunks = [];
    this.lines = [];
  }
}

export function useRestoreReports(currentSessionRef: RefObject<ActiveSession | null>) {
  const audit = useRef(new RestoreReportBuffer()).current;
  const issues = useRef(new RestoreReportBuffer()).current;
  const latestAuditLogRef = useRef<Blob | null>(null);
  const latestIssuesLogRef = useRef<Blob | null>(null);

  const resetReports = (resumed: boolean) => {
    audit.clear();
    issues.clear();
    if (resumed) {
      const notice = 'Earlier file details are unavailable after resuming; check the original output and any earlier reports.';
      appendReportLine(notice, true);
    }
    latestAuditLogRef.current = null;
    latestIssuesLogRef.current = null;
  };

  const appendReportLine = (line: string, needsReview: boolean) => {
    audit.append(line);
    if (needsReview) issues.append(line);
  };

  const downloadReport = (filename: string, finalReport: Blob | null, buffer: RestoreReportBuffer, emptyText: string) => {
    const notice = currentSessionRef.current?.outputMode === 'zip'
      ? "This ZIP restore has not produced a final report. Entries may belong to an archive that was not saved; check your downloads.\r\n"
      : '';
    const url = URL.createObjectURL(finalReport ?? buffer.toBlob(notice, emptyText));
    const link = document.createElement('a');
    link.href = url;
    link.download = filename;
    document.body.appendChild(link);
    link.click();
    link.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  };

  const downloadAuditLog = () => downloadReport('restoration_log.txt', latestAuditLogRef.current, audit, 'No logs recorded.');
  const downloadIssuesLog = () => downloadReport('restoration_issues.txt', latestIssuesLogRef.current, issues, 'No issues recorded.');

  const finalizeReports = (stats: ReportTotals) => {
    const auditHeader = [
      "==================================================================",
      "TAKEOUTFIX - RESTORATION LOG",
      "==================================================================",
      `Generated: ${new Date().toISOString()}`,
      `Application: TakeoutFix Metadata Restorer`,
      `Files Processed: ${stats.scanned}`,
      `Metadata Writes Reported Successful: ${stats.matched}`,
      `Files Needing Review: ${stats.unmatched}`,
      `Metadata Fallbacks: ${stats.exifFailed}`,
      `Errors: ${stats.errors}`,
      "==================================================================",
      "Check restored files in your photo app; metadata is not independently verified by this report.",
      ""
    ].join('\r\n');

    const issuesHeader = [
      "==================================================================",
      "TAKEOUTFIX - RESTORATION ISSUES & REVIEW REPORT",
      "==================================================================",
      `Generated: ${new Date().toISOString()}`,
      `Files Needing Review: ${stats.unmatched}`,
      `Metadata Fallbacks: ${stats.exifFailed}`,
      `Errors: ${stats.errors}`,
      "==================================================================",
      ""
    ].join('\r\n');

    const auditReport = audit.toBlob(auditHeader, '');
    const issuesReport = issues.toBlob(issuesHeader, stats.unmatched || stats.exifFailed || stats.errors
      ? "Issues were recorded in the totals; details may be unavailable from a previous session."
      : "No errors or files needing review were recorded.");
    latestAuditLogRef.current = auditReport;
    latestIssuesLogRef.current = issuesReport;
    audit.clear();
    issues.clear();
    return { auditReport, issuesReport };
  };

  return { appendReportLine, resetReports, downloadAuditLog, downloadIssuesLog, finalizeReports };
}

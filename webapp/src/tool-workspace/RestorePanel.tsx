import { useEffect, useRef, useState, useMemo } from "react"
import { FolderUp, HardDrive, Play, Square, Pause, AlertTriangle, Download, RotateCcw, Archive } from "lucide-react"
import { Button } from "../components/ui/button"
import { Card, CardContent, CardHeader } from "../components/ui/card"
import { Progress } from "../components/ui/progress"
import type { LogEntry } from "./useToolPipeline"
import { hasCompleteSessionScan, type ActiveSession } from "../lib/SessionManager"
import { usePersistentHandles } from "../hooks/usePersistentHandles"
import { useSettingsStore } from "../store/useSettingsStore"
import { downloadSyncScript } from "../services/restoration/WindowsDateSyncScript"
import { GUEST_MAX_FILES } from "./guestQuota"

interface RestorePanelProps {
  elapsedSeconds?: number
  speedMBs?: string
  downloadAuditLog?: () => void
  downloadIssuesLog?: () => void
  readiness?: string
  restoreStatus: string
  plan: string
  takeoutFolder: FileSystemDirectoryHandle | null
  outputFolder: FileSystemDirectoryHandle | null
  zipFile: File | null
  setZipFile: (f: File | null) => void
  setTakeoutFolder: (h: FileSystemDirectoryHandle | null) => void
  isDragOver: boolean
  isProcessing: boolean
  isPaused: boolean
  progress: number
  stats: { scanned: number; matched: number; unmatched: number; exifFailed: number; errors: number; total: number }
  logs: LogEntry[]
  logTab: 'all' | 'restored' | 'errors' | 'skipped' | 'exif'
  setLogTab: (tab: 'all' | 'restored' | 'errors' | 'skipped' | 'exif') => void
  logContainerRef: React.RefObject<HTMLDivElement>
  getEstimatedRestoreTime: () => string
  pendingSession: ActiveSession | null
  canManagePendingSession: boolean
  discardPendingSession: () => void
  handleDragOver: (e: React.DragEvent<HTMLDivElement>) => void
  handleDragLeave: () => void
  handleDrop: (e: React.DragEvent<HTMLDivElement>) => void
  handleSelectTakeout: () => void
  handleSelectOutput: () => void
  handleReGrantPermissions: () => void
  startProcessing: (useZip?: boolean) => void
  zipMode: boolean
  cancelProcessing: () => void
  pauseProcessing: () => void
  resumeProcessing: () => void
  resetForNewRestore: () => void
  sessionFiles?: number
  sessionBytes?: number
  currentUsedFiles?: number
  currentUsedBytes?: number
  formatByteSize?: (bytes: number) => string
}

export function RestorePanel({
  elapsedSeconds = 0,
  speedMBs = '0.0',
  downloadAuditLog,
  downloadIssuesLog,
  readiness,
  restoreStatus,
  takeoutFolder,
  outputFolder,
  zipFile,
  setZipFile,
  setTakeoutFolder,
  isDragOver,
  isProcessing,
  isPaused,
  progress,
  stats,
  logs,
  logTab,
  setLogTab,
  logContainerRef,
  getEstimatedRestoreTime,
  pendingSession,
  canManagePendingSession,
  discardPendingSession,
  handleDragOver,
  handleDragLeave,
  handleDrop,
  handleSelectTakeout,
  handleSelectOutput,
  handleReGrantPermissions,
  startProcessing,
  cancelProcessing,
  pauseProcessing,
  resumeProcessing,
  resetForNewRestore,
  plan = 'guest',
  currentUsedFiles = 0,
  currentUsedBytes = 0,
  sessionFiles = 0,
  sessionBytes = 0,
  formatByteSize = (bytes: number) => `${(bytes / (1024 * 1024)).toFixed(1)} MB`,
}: RestorePanelProps) {
  const [agreedToTerms, setAgreedToTerms] = useState(false)
  const guestFilesUsed = Math.min(currentUsedFiles, GUEST_MAX_FILES)
  const guestQuotaPercent = (guestFilesUsed / GUEST_MAX_FILES) * 100
  const [folderPickerUnavailable, setFolderPickerUnavailable] = useState(false)
  useEffect(() => setFolderPickerUnavailable(!window.showDirectoryPicker), [])
  const zipInputRef = useRef<HTMLInputElement>(null)
  const organizeYearMonth = useSettingsStore((s) => s.organizeYearMonth)
  const setOrganizeYearMonth = useSettingsStore((s) => s.setOrganizeYearMonth)

  const formatElapsedTime = (totalSec: number): string => {
    const h = Math.floor(totalSec / 3600)
    const m = Math.floor((totalSec % 3600) / 60)
    const s = totalSec % 60
    const pad = (n: number) => String(n).padStart(2, '0')
    if (h > 0) return `${pad(h)}:${pad(m)}:${pad(s)}`
    return `${pad(m)}:${pad(s)}`
  }

  // Persistent handle restore — auto-re-grants on tab reopen (VS Code model)
  const { needsReGrant, storedFolderName, reGrantState, reGrantAccess } = usePersistentHandles()

  const handleReGrantBanner = async () => {
    const handles = await reGrantAccess()
    if (handles?.takeout) setTakeoutFolder(handles.takeout)
    if (handles?.output) {
      window.dispatchEvent(new CustomEvent('takeoutfix-restore-output', { detail: handles.output }))
    }
  }

  // Deduplicate and filter logs
  const dedupedLogs = useMemo(() => {
    const map = new Map<string, LogEntry>()
    for (const log of logs) {
      if (log.filename) {
        const key = `${log.path ? log.path.join('/') + '/' : ''}${log.filename}`
        map.set(key, log)
      } else if (log.msg) {
        map.set(`msg-${log.msg}`, log)
      }
    }
    return Array.from(map.values())
  }, [logs])

  const restoredLogs = useMemo(() => dedupedLogs.filter(l => l.level === 'success'), [dedupedLogs])
  const errorLogs = useMemo(() => dedupedLogs.filter(l => l.level === 'error'), [dedupedLogs])
  const skippedLogs = useMemo(() => dedupedLogs.filter(l => {
    const isExif = l.action?.startsWith('Copied (EXIF') || l.action?.includes('Meta fallback')
    return l.level === 'warn' && !isExif
  }), [dedupedLogs])
  const fallbackLogs = useMemo(() => dedupedLogs.filter(l => {
    return l.action?.startsWith('Copied (EXIF') || l.action?.includes('Meta fallback')
  }), [dedupedLogs])

  const currentDisplayLogs = useMemo(() => {
    if (logTab === 'restored') return restoredLogs
    if (logTab === 'errors') return errorLogs
    if (logTab === 'skipped') return skippedLogs
    if (logTab === 'exif') return fallbackLogs
    return dedupedLogs
  }, [logTab, dedupedLogs, restoredLogs, errorLogs, skippedLogs, fallbackLogs])

  const logFilters = [
    { id: 'all', label: 'All', count: dedupedLogs.length, empty: isProcessing ? 'Waiting for the first file to finish.' : 'No activity recorded.' },
    { id: 'restored', label: 'Restored', count: restoredLogs.length, empty: 'No restored files recorded.' },
    { id: 'errors', label: 'Errors', count: errorLogs.length, empty: 'No errors recorded.' },
    { id: 'skipped', label: 'Skipped', count: skippedLogs.length, empty: 'No skipped files recorded.' },
    { id: 'exif', label: 'Fallback', count: fallbackLogs.length, empty: 'No fallback copies recorded.' },
  ] as const

  return (
    <div className="flex-grow w-full max-w-[1440px] mx-auto px-3 sm:px-5 md:px-6 py-3 sm:py-4 text-zinc-900 dark:text-zinc-100 flex flex-col transition-colors space-y-3">

      {/* Persistent Handle Re-grant Banner */}
      {needsReGrant && !takeoutFolder && (
        <div className="flex flex-wrap items-center justify-between gap-3 rounded-lg border border-zinc-200 bg-zinc-50 px-4 py-3 text-sm dark:border-zinc-800 dark:bg-zinc-900">
          <p className="min-w-0 break-words text-zinc-800 dark:text-zinc-300">
            Allow folder access to reopen {storedFolderName ? <strong>{storedFolderName}</strong> : 'your previous workspace'}.
          </p>
          <button
            type="button"
            onClick={handleReGrantBanner}
            disabled={reGrantState === 'granting'}
            className="btn-monochrome-secondary flex shrink-0 cursor-pointer items-center gap-1.5 rounded-lg px-3.5 py-1.5 text-xs font-semibold disabled:opacity-60"
          >
            {reGrantState === 'granting'
              ? <><RotateCcw aria-hidden="true" className="w-3.5 h-3.5 motion-safe:animate-spin" /> Requesting access…</>
              : 'Allow folder access'}
          </button>
        </div>
      )}

      {/* Header Bar */}
      <header className="flex flex-wrap items-start justify-between gap-4 py-4 sm:py-6">
        <div className="max-w-2xl">
          <h1 id="restore-workspace-heading" tabIndex={-1} className="text-2xl font-semibold tracking-tight sm:text-3xl">Restore your Google Takeout photos</h1>
          <p className="mt-2 text-sm leading-relaxed text-foreground">Add available dates and locations to supported copies. Your photos stay on this device. Keep the original export as a backup.</p>
          <a href="/restore-data#before-after" className="mt-2 inline-flex min-h-9 items-center text-sm font-medium underline underline-offset-4">Try a sample export</a>
        </div>

        <div className="flex min-h-5 flex-wrap items-center gap-2">
          {sessionBytes > 0 && (
            <span className="text-[11px] font-mono font-medium text-zinc-700 dark:text-zinc-300 px-2.5 py-0.5 rounded-md bg-zinc-100 dark:bg-zinc-800/60 border border-zinc-200 dark:border-zinc-700/40">
              {formatByteSize(sessionBytes)} ({sessionFiles.toLocaleString()} files)
            </span>
          )}
          <span role="status" className="text-sm font-medium text-foreground">
            {isProcessing ? (isPaused ? 'Paused' : 'Restoring photos…') : restoreStatus || readiness}
          </span>
        </div>
      </header>

      {/* Banners */}
      <div className="empty:hidden space-y-3">
        {/* Resumption Banner */}
        {pendingSession && (
          <div className="space-y-2.5 rounded-lg border border-zinc-200 bg-zinc-50 p-4 text-left dark:border-zinc-800 dark:bg-zinc-900">
            <h2 className="text-sm font-semibold">Saved restore</h2>
            {canManagePendingSession ? <><p className="text-xs sm:text-sm text-zinc-700 dark:text-zinc-300 leading-relaxed">
              We found a pending restoration for <strong>{pendingSession.takeoutName}</strong> ({pendingSession.scannedCount} of {pendingSession.totalFiles} files processed).
            </p>
            <p className="text-xs sm:text-sm text-zinc-700 dark:text-zinc-300">If this restore is running in another tab, return to that tab instead of resuming or discarding it here.</p>
            {!hasCompleteSessionScan(pendingSession) && <p className="text-xs sm:text-sm text-zinc-700 dark:text-zinc-300">The scan did not finish. Discard this session and start again to include all files.</p>}
            <div className="flex gap-2.5">
              <Button
                onClick={handleReGrantPermissions}
                disabled={!hasCompleteSessionScan(pendingSession)}
                className="btn-monochrome-primary rounded-lg px-3.5 py-1.5 text-xs font-semibold cursor-pointer"
              >
                Resume Restoration
              </Button>
              <Button
                onClick={discardPendingSession}
                className="btn-monochrome-secondary rounded-lg px-3.5 py-1.5 text-xs font-semibold cursor-pointer"
              >
                Discard
              </Button>
            </div></> : <p className="text-xs sm:text-sm text-zinc-700 dark:text-zinc-300 leading-relaxed">Sign in to the account that started this restore to resume or discard it. The saved restore remains on this browser.</p>}
          </div>
        )}

      </div>

      <div className="space-y-4 sm:space-y-5">
          <div className="grid gap-4 md:grid-cols-2">
            <Card
              onDragOver={handleDragOver}
              onDragLeave={handleDragLeave}
              onDrop={(event) => {
                if (isProcessing) {
                  event.preventDefault()
                  handleDragLeave()
                  return
                }
                handleDrop(event)
              }}
              className={`min-w-0 bg-zinc-50 shadow-none dark:bg-zinc-900/60 ${isDragOver && !isProcessing ? 'border-foreground ring-1 ring-foreground' : 'border-zinc-200 dark:border-zinc-800'}`}
            >
              <CardHeader className="px-4 pb-3 pt-4 sm:px-5 sm:pt-5">
                <h2 className="text-base font-semibold">1. Choose your Takeout export</h2>
                <p className="text-sm text-zinc-600 dark:text-zinc-400">Keep your photos and their JSON files together.</p>
              </CardHeader>
              <CardContent className="space-y-3 px-4 pb-4 sm:px-5 sm:pb-5">
                {(zipFile || takeoutFolder) && (
                  <p className="break-all text-sm"><span className="font-medium">Selected:</span> {zipFile?.name ?? takeoutFolder?.name}</p>
                )}
                <input
                  ref={zipInputRef}
                  type="file"
                  accept=".zip"
                  hidden
                  onChange={(event) => {
                    const file = event.currentTarget.files?.[0]
                    if (file) {
                      setZipFile(file)
                      setTakeoutFolder(null)
                    }
                    event.currentTarget.value = ''
                  }}
                />
                <div className="flex flex-wrap gap-2">
                  <Button type="button" disabled={isProcessing} onClick={() => zipInputRef.current?.click()} className="btn-monochrome-secondary min-h-10">
                    <Archive aria-hidden="true" className="h-4 w-4" />
                    Choose ZIP
                  </Button>
                  {!folderPickerUnavailable && (
                    <Button type="button" disabled={isProcessing} onClick={handleSelectTakeout} className="btn-monochrome-secondary min-h-10">
                      <FolderUp aria-hidden="true" className="h-4 w-4" />
                      Choose Takeout folder
                    </Button>
                  )}
                </div>
                {!zipFile && !takeoutFolder && (
                  <p className="text-sm text-zinc-600 dark:text-zinc-400">
                    {folderPickerUnavailable ? 'You can also drop a ZIP here.' : 'You can also drop a ZIP or extracted folder here.'}
                  </p>
                )}
              </CardContent>
            </Card>

            <Card className="min-w-0 border-zinc-200 bg-zinc-50 shadow-none dark:border-zinc-800 dark:bg-zinc-900/60">
              <CardHeader className="px-4 pb-3 pt-4 sm:px-5 sm:pt-5">
                <h2 className="text-base font-semibold">2. Save restored copies</h2>
                <p className="text-sm text-zinc-600 dark:text-zinc-400">
                  {folderPickerUnavailable ? 'This browser saves restored copies as a ZIP. Use the download option below.' : 'Choose a separate folder, or download the results as a ZIP below.'}
                </p>
              </CardHeader>
              {(!folderPickerUnavailable || outputFolder) && (
                <CardContent className="space-y-3 px-4 pb-4 sm:px-5 sm:pb-5">
                  {outputFolder && (
                    <p className="break-all text-sm"><span className="font-medium">Selected:</span> {outputFolder.name}</p>
                  )}
                  {!folderPickerUnavailable && (
                    <Button type="button" disabled={isProcessing} onClick={handleSelectOutput} className="btn-monochrome-secondary min-h-10">
                      <HardDrive aria-hidden="true" className="h-4 w-4" />
                      Choose output folder
                    </Button>
                  )}
                </CardContent>
              )}
            </Card>
          </div>

          {/* Restore options and actions */}
            <div className="p-3 sm:p-3.5 rounded-xl bg-zinc-50 dark:bg-zinc-900/60 border border-zinc-200 dark:border-zinc-800 space-y-2.5">
            {/* Options Strip: Checkboxes + Help */}
            <div className="border-b border-zinc-100 pb-3.5 text-xs text-zinc-700 dark:border-white/5 dark:text-zinc-300 sm:text-sm">
              <div className="flex flex-wrap items-center gap-5">
                <label className="flex items-center gap-2.5 cursor-pointer select-none">
                  <input
                    type="checkbox"
                    checked={organizeYearMonth}
                    onChange={(e) => setOrganizeYearMonth(e.target.checked)}
                    className="w-4 h-4 rounded border-zinc-300 dark:border-white/10 bg-white dark:bg-zinc-900 text-zinc-900 dark:text-white cursor-pointer accent-zinc-800 shrink-0"
                  />
                  <span>Organize copies into year and month folders</span>
                </label>

                <label className="flex items-center gap-2.5 cursor-pointer select-none">
                  <input
                    type="checkbox"
                    checked={agreedToTerms}
                    onChange={(e) => setAgreedToTerms(e.target.checked)}
                    className="w-4 h-4 rounded border-zinc-300 dark:border-white/10 bg-white dark:bg-zinc-900 text-zinc-900 dark:text-white cursor-pointer accent-zinc-800 shrink-0"
                  />
                  <span>I agree to the <a href="/terms" target="_blank" rel="noopener noreferrer" className="underline hover:text-zinc-900 dark:hover:text-white">Terms of Service</a></span>
                </label>
              </div>

            </div>

            <details className="text-sm text-zinc-600 dark:text-zinc-400">
              <summary className="w-fit cursor-pointer font-medium">Restore tips</summary>
              <div className="mt-2 space-y-2 rounded-lg border border-zinc-200 bg-zinc-50 px-3 py-2 leading-relaxed dark:border-zinc-800 dark:bg-zinc-900">
                <div>
                  <strong className="text-zinc-900 dark:text-white">Dates and location:</strong> The tool attempts to add available details to supported files. Video support is limited to container timestamps; location and display behavior vary by format and photo app.
                </div>
                <div>
                  <strong className="text-zinc-900 dark:text-white">Folder dates:</strong> Operating-system file dates are separate from the dates inside your photos. The optional timestamp helpers require further testing; keep your backup and do not rely on them yet.
                </div>
                <div>
                  <strong className="text-zinc-900 dark:text-white">Files outside the supported list:</strong> The tool does not copy every type of file in your export. Keep the original Takeout download, including its extra details files.
                </div>
                <div>
                  <strong className="text-zinc-900 dark:text-white">Download as ZIP:</strong> Allow downloads if your browser asks, then check that every ZIP part is saved and opens. Part sizes depend on your device. If a file is too large, save to a folder or use the desktop app.
                </div>
              </div>
            </details>

            {(isProcessing || progress > 0) && <div className="p-2 sm:p-2.5 rounded-lg bg-zinc-50/80 dark:bg-zinc-900/80 border border-zinc-200/80 dark:border-zinc-800">
              <div className="grid grid-cols-3 gap-2 text-center divide-x divide-zinc-200 dark:divide-zinc-800">
                <div>
                  <div className="text-xs font-semibold text-zinc-600 dark:text-zinc-400">Elapsed time</div>
                  <div className="text-sm sm:text-base lg:text-lg font-mono font-semibold text-zinc-800 dark:text-zinc-200 mt-0.5">
                    {formatElapsedTime(elapsedSeconds)}
                  </div>
                </div>
                <div>
                  <div className="text-xs font-semibold text-zinc-600 dark:text-zinc-400">Estimated time</div>
                  <div className="mt-0.5 break-words text-sm font-semibold tabular-nums text-zinc-800 dark:text-zinc-200 sm:text-base lg:text-lg">
                    {isProcessing ? getEstimatedRestoreTime() : 'Unavailable'}
                  </div>
                </div>
                <div>
                  <div className="text-xs font-semibold text-zinc-600 dark:text-zinc-400">Average speed</div>
                  <div className="text-sm sm:text-base lg:text-lg font-mono font-semibold text-zinc-800 dark:text-zinc-200 mt-0.5">
                    {isProcessing ? `${speedMBs} MB/s` : 'Unavailable'}
                  </div>
                </div>
              </div>

              {/* Progress Bar (Visible while processing or completed) */}
              {(isProcessing || progress > 0) && (
                <div className="pt-3 mt-3 border-t border-zinc-200/60 dark:border-white/5">
                  <div className="flex justify-between items-center text-xs sm:text-sm text-zinc-600 dark:text-zinc-400 font-semibold mb-1.5">
                    <span>Restoration Progress</span>
                    <span>{progress}%</span>
                  </div>
                  <Progress aria-label="Restoration progress" value={progress} className="h-2 bg-zinc-200 dark:bg-white/10 rounded-full" />
                </div>
              )}
            </div>}

            {/* Action Buttons */}
            <div>
              {!isProcessing && progress === 0 ? (
                <div className="flex flex-col sm:flex-row gap-3">
                  {(!folderPickerUnavailable || outputFolder) && (
                    <Button
                      disabled={!(takeoutFolder || zipFile) || !outputFolder || !agreedToTerms}
                      onClick={() => startProcessing(false)}
                      className={`${outputFolder ? 'btn-monochrome-primary' : 'btn-monochrome-secondary'} flex-1 min-h-10 font-semibold disabled:opacity-40`}
                    >
                      Restore to folder
                    </Button>
                  )}
                  <Button
                    disabled={!(takeoutFolder || zipFile) || !agreedToTerms}
                    onClick={() => startProcessing(true)}
                    className={`${outputFolder ? 'btn-monochrome-secondary' : 'btn-monochrome-primary'} flex-1 min-h-10 font-semibold disabled:opacity-40`}
                  >
                    Restore and download ZIP
                  </Button>
                </div>
              ) : isProcessing ? (
                <div className="flex gap-3">
                  {isPaused ? (
                    <Button
                      onClick={resumeProcessing}
                      className="btn-monochrome-primary flex-1 h-9 text-xs rounded-lg motion-safe:transition-colors cursor-pointer flex items-center justify-center gap-2 font-semibold"
                    >
                      <Play className="w-4 h-4 fill-current" /> Resume
                    </Button>
                  ) : (
                    <Button
                      onClick={pauseProcessing}
                      className="btn-monochrome-primary flex-1 h-9 text-xs rounded-lg motion-safe:transition-colors cursor-pointer flex items-center justify-center gap-2 font-semibold"
                    >
                      <Pause className="w-4 h-4 fill-current" /> Pause
                    </Button>
                  )}
                  <Button
                    onClick={cancelProcessing}
                    className="btn-monochrome-secondary flex-1 h-9 text-xs rounded-lg motion-safe:transition-colors cursor-pointer flex items-center justify-center gap-2 font-semibold"
                  >
                    <Square className="w-4 h-4 fill-current" /> Cancel
                  </Button>
                </div>
              ) : (
                <div className="flex flex-col sm:flex-row gap-3">
                  <Button
                    onClick={() => downloadSyncScript()}
                    className="btn-monochrome-secondary flex-1 h-9 text-xs rounded-lg font-semibold cursor-pointer flex items-center justify-center gap-2"
                  >
                    <Download className="w-4 h-4" /> Download Timestamp Sync Script
                  </Button>
                  <Button
                    onClick={resetForNewRestore}
                    className="btn-monochrome-primary flex-1 h-9 text-xs rounded-lg font-semibold cursor-pointer flex items-center justify-center gap-2"
                  >
                    <RotateCcw className="w-4 h-4" /> Start Another Restoration
                  </Button>
                </div>
              )}
            </div>
          </div>

          {/* Restore access and usage */}
          <section aria-labelledby="restore-usage-heading" className="space-y-3 rounded-lg border border-zinc-200 bg-zinc-50 px-4 py-3 dark:border-zinc-800 dark:bg-zinc-900/60">
            <div className="flex flex-wrap items-center justify-between gap-x-4 gap-y-2">
              <div className="min-w-0">
                <h2 id="restore-usage-heading" className="text-sm font-semibold text-foreground">
                  {plan === 'guest' ? 'Guest allowance' : 'Processed volume'}
                </h2>
                <p className="mt-0.5 text-xs text-zinc-600 dark:text-zinc-400">
                  {plan === 'guest' ? 'Sign in for free to remove the guest limit.' : 'Your browser and device determine practical limits.'}
                </p>
              </div>

              <div className="flex flex-wrap items-center gap-x-3 gap-y-2">
                <p className="text-sm font-semibold tabular-nums text-foreground">
                  {plan === 'guest'
                    ? `${guestFilesUsed} of ${GUEST_MAX_FILES} files used`
                    : `${formatByteSize(sessionBytes || currentUsedBytes)} ${sessionFiles > 0 ? `(${sessionFiles.toLocaleString()} files)` : ''}`}
                </p>

                {plan === 'guest' && (
                  <button
                    type="button"
                    onClick={() => window.dispatchEvent(new CustomEvent('takeoutfix:open-auth-modal', { detail: { mode: 'signin' } }))}
                    className="btn-monochrome-secondary inline-flex min-h-9 items-center whitespace-nowrap rounded-md px-3 text-xs font-semibold"
                  >
                    Sign in
                  </button>
                )}
              </div>
            </div>

            {plan === 'guest' && (
              <Progress
                aria-label="Guest quota used"
                value={guestQuotaPercent}
                className="h-1.5 rounded-full bg-zinc-200 dark:bg-zinc-800"
              />
            )}
          </section>

          {(isProcessing || progress > 0 || dedupedLogs.length > 0) && <>
          <dl aria-label="Restoration summary" className="grid grid-cols-2 gap-x-5 gap-y-3 rounded-lg border border-zinc-200 bg-zinc-50 px-4 py-3 dark:border-zinc-800 dark:bg-zinc-900 sm:grid-cols-4">
            <div>
              <dt className="text-xs text-zinc-600 dark:text-zinc-400">Scanned</dt>
              <dd className="mt-1 break-words text-sm font-semibold tabular-nums">{stats.scanned.toLocaleString()}{stats.total > 0 && ` of ${stats.total.toLocaleString()}`}</dd>
            </div>
            <div>
              <dt className="text-xs text-zinc-600 dark:text-zinc-400">Dates restored</dt>
              <dd className="mt-1 text-sm font-semibold tabular-nums">{stats.matched.toLocaleString()}</dd>
            </div>
            <div>
              <dt className="text-xs text-zinc-600 dark:text-zinc-400">Needs review</dt>
              <dd className="mt-1 text-sm font-semibold tabular-nums">{(stats.unmatched + stats.exifFailed).toLocaleString()}</dd>
            </div>
            <div>
              <dt className="text-xs text-zinc-600 dark:text-zinc-400">Errors</dt>
              <dd className="mt-1 text-sm font-semibold tabular-nums">{stats.errors.toLocaleString()}</dd>
            </div>
          </dl>


          {/* Restoration activity */}
          <div className="flex min-h-[300px] flex-col overflow-hidden rounded-lg border border-zinc-200 bg-zinc-50 dark:border-zinc-800 dark:bg-zinc-900">
            {/* Logs Header */}
            <div className="flex flex-wrap items-center justify-between gap-3 border-b border-zinc-200 px-3.5 py-2 dark:border-zinc-800">
              <div className="flex flex-wrap items-center gap-4">
                <h2 id="restore-activity-title" tabIndex={-1} className="text-sm font-semibold text-zinc-900 dark:text-white">
                  Activity log
                </h2>
                <div role="group" aria-label="Filter activity" className="flex flex-wrap items-center gap-1 text-xs sm:text-sm">
                  {logFilters.filter(({ id, count }) => id !== 'exif' || count > 0 || logTab === id).map(({ id, label, count }) => (
                    <button
                      key={id}
                      type="button"
                      aria-pressed={logTab === id}
                      onClick={() => setLogTab(id)}
                      className="min-h-8 cursor-pointer rounded-md px-2 text-zinc-600 hover:bg-zinc-100 aria-pressed:bg-zinc-200 aria-pressed:font-semibold aria-pressed:text-zinc-900 dark:text-zinc-400 dark:hover:bg-zinc-800 dark:aria-pressed:bg-zinc-700 dark:aria-pressed:text-zinc-100"
                    >
                      {label} ({count})
                    </button>
                  ))}
                </div>
              </div>

              <div className="flex flex-wrap items-center gap-2.5">
                {downloadAuditLog && (
                  <button
                    type="button"
                    onClick={downloadAuditLog}
                    title="Download restoration log (restoration_log.txt)"
                    className="text-xs text-zinc-700 dark:text-zinc-300 hover:text-zinc-900 dark:hover:text-white px-3 py-1.5 rounded-lg bg-zinc-100 dark:bg-zinc-800 border border-zinc-200 dark:border-zinc-700 font-medium flex items-center gap-1.5 cursor-pointer transition-colors"
                  >
                    <Download className="w-3.5 h-3.5" /> Download Log
                  </button>
                )}
                {downloadIssuesLog && (
                  <button
                    type="button"
                    onClick={downloadIssuesLog}
                    title="Download issues summary (restoration_issues.txt)"
                    className="text-xs text-amber-800 dark:text-amber-300 hover:text-amber-900 dark:hover:text-amber-200 px-3 py-1.5 rounded-lg bg-amber-500/10 border border-amber-500/30 font-medium flex items-center gap-1.5 cursor-pointer transition-colors"
                  >
                    <AlertTriangle className="w-3.5 h-3.5" /> Issues Report
                  </button>
                )}
              </div>
            </div>

            <div ref={logContainerRef} role="region" aria-labelledby="restore-activity-title" tabIndex={0} className="max-h-[260px] flex-grow overflow-y-auto p-3 text-sm leading-relaxed focus-visible:outline focus-visible:-outline-offset-2 sm:max-h-[320px] sm:p-4 xl:max-h-[380px]">
              {currentDisplayLogs.length === 0 ? (
                <div className="flex items-center justify-center py-12 text-zinc-600 dark:text-zinc-400">
                  {logFilters.find(({ id }) => id === logTab)?.empty}
                </div>
              ) : (
                <div className="divide-y divide-zinc-200 dark:divide-zinc-800">
                  {currentDisplayLogs.map((log, i) => {
                    if (log.msg) {
                      return <div key={i} className="break-words py-2 text-zinc-600 dark:text-zinc-400">{log.msg}</div>
                    }
                    if (log.level !== 'success' && log.level !== 'warn' && log.level !== 'error') return null

                    const pathStr = log.path ? `/${log.path.join('/')}/` : ''
                    const fullFilename = `${pathStr}${log.filename}`

                    const fallback = log.action?.startsWith('Copied (EXIF') || log.action?.includes('Meta fallback')
                    const status = log.level === 'success' ? 'Restored'
                      : log.level === 'warn' ? (fallback ? 'Fallback copy' : 'Needs review') : 'Error'
                    const statusColor = log.level === 'success' ? 'text-emerald-800 dark:text-emerald-400'
                      : log.level === 'warn' ? 'text-amber-900 dark:text-amber-400' : 'text-rose-800 dark:text-rose-400'
                    const detail = log.level === 'error' ? log.action?.replace(/^Error:\s*/i, '') || 'Unknown error'
                      : log.action === status ? '' : log.action
                    return (
                      <div key={i} className="space-y-0.5 py-2 [overflow-wrap:anywhere]">
                        <div className="flex flex-wrap items-baseline gap-x-2">
                          <span className={`text-xs font-semibold ${statusColor}`}>{status}</span>
                          <span>{fullFilename}</span>
                        </div>
                        {(detail || log.output) && (
                          <div className="whitespace-pre-wrap text-xs text-zinc-600 dark:text-zinc-400">
                            {detail && <div>{detail}</div>}
                            {log.output && <div>{log.output}</div>}
                          </div>
                        )}
                      </div>
                    )
                  })}
                </div>
              )}
            </div>
          </div>
          </>}
      </div>

    </div>
  )
}

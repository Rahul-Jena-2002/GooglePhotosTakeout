/**
 * Provides account guards and connects the restore pipeline to its workspace and dialogs.
 */
import React, { useEffect, useState } from "react"
import AdBlockGate from "../../components/monetization/AdBlockGate"
import { AuthProvider, useAuth } from "../../contexts/AuthContext"
import { ToastContainer } from "../../components/ui/toast"
import { useToolPipeline } from "../../tool-workspace/useToolPipeline"
import { RestorePanel } from "../../tool-workspace/RestorePanel"
import { ToolModals } from "../../tool-workspace/ToolModals"

// ---------------------------------------------------------------------------
// Inner component — rendered inside AuthProvider
// ---------------------------------------------------------------------------
export function ToolWorkspaceContent() {
  const { user, userData, loading, login, maintenance } = useAuth()
  const [interactive, setInteractive] = useState(false)
  useEffect(() => setInteractive(true), [])

  // ── Pipeline hook (all state + handlers) ──────────────────────────────────
  const pipeline = useToolPipeline()

  // ── Restore complete modal state ──────────────────────────────────────────
  const [showRestoreComplete, setShowRestoreComplete] = useState(false)
  const [frozenStats, setFrozenStats] = useState({ scanned: 0, matched: 0, needsReview: 0, errors: 0 })
  // Track previous isProcessing to detect the exact true→false transition
  const wasProcessingRef = React.useRef(false)

  useEffect(() => {
    const wasProcessing = wasProcessingRef.current
    wasProcessingRef.current = pipeline.isProcessing

    // A stopped run may be completed, cancelled, or interrupted; the summary does not assume success.
    if (wasProcessing && !pipeline.isProcessing && pipeline.stats.scanned > 0 && !showRestoreComplete && !pipeline.quotaAlert && !pipeline.popupModal) {
      const timer = setTimeout(() => {
        setFrozenStats({
          scanned: pipeline.stats.scanned,
          matched: pipeline.stats.matched,
          needsReview: pipeline.stats.unmatched + pipeline.stats.exifFailed,
          errors: pipeline.stats.errors,
        })
        setShowRestoreComplete(true)
      }, 600)
      return () => clearTimeout(timer)
    }
  }, [pipeline.isProcessing])

  // ── Auth / system guards (all hooks are above — React rules of hooks) ──────
  if (maintenance || (user && userData?.suspended)) {
    return (
      <div className="min-h-[calc(100vh-64px)] bg-background px-6 py-16 text-foreground">
        <section className="mx-auto max-w-xl" aria-labelledby="restore-unavailable-title">
          <h1 id="restore-unavailable-title" className="text-2xl font-semibold tracking-tight sm:text-3xl">
            {maintenance ? "Restore tool under maintenance" : "Account suspended"}
          </h1>
          <p className="mt-3 text-muted-foreground">
            {maintenance
              ? "The online restore tool is temporarily unavailable. Try again later."
              : "This account cannot start a restore. Contact support for help with your account."}
          </p>
          <a href={maintenance ? "/" : "/support"} className="mt-5 inline-flex min-h-11 items-center font-medium underline underline-offset-4">
            {maintenance ? "Back to TakeoutFix home" : "Contact support"}
          </a>
        </section>
      </div>
    )
  }


  // ── Main workspace layout ──────────────────────────────────────────────────
  return (
    <AdBlockGate>
      <div className="tool-workspace-root w-full min-h-[calc(100vh-64px)] h-auto flex flex-col bg-[#F6F6F8] dark:bg-[#101114] text-zinc-900 dark:text-zinc-100 transition-colors duration-150">
        <fieldset className="min-w-0" disabled={!interactive || (loading && !!user && !pipeline.isProcessing)}>
        <RestorePanel
          readiness={!interactive ? "Preparing…" : loading ? "Checking account…" : undefined}
          restoreStatus={pipeline.restoreStatus}
          plan={pipeline.plan}
          takeoutFolder={pipeline.takeoutFolder}
          outputFolder={pipeline.outputFolder}
          zipFile={pipeline.zipFile}
          setZipFile={pipeline.setZipFile}
          setTakeoutFolder={pipeline.setTakeoutFolder}
          isDragOver={pipeline.isDragOver}
          isProcessing={pipeline.isProcessing}
          isPaused={pipeline.isPaused}
          progress={pipeline.progress}
          stats={pipeline.stats}
          logs={pipeline.logs}
          logTab={pipeline.logTab}
          setLogTab={pipeline.setLogTab}
          logContainerRef={pipeline.logContainerRef as React.RefObject<HTMLDivElement>}
          getEstimatedRestoreTime={pipeline.getEstimatedRestoreTime}
          pendingSession={pipeline.pendingSession}
          canManagePendingSession={pipeline.canManagePendingSession}
          discardPendingSession={pipeline.discardPendingSession}
          handleDragOver={pipeline.handleDragOver}
          handleDragLeave={pipeline.handleDragLeave}
          handleDrop={pipeline.handleDrop}
          handleSelectTakeout={pipeline.handleSelectTakeout}
          handleSelectOutput={pipeline.handleSelectOutput}
          handleReGrantPermissions={pipeline.handleReGrantPermissions}
          startProcessing={pipeline.startProcessing}
          cancelProcessing={pipeline.cancelProcessing}
          pauseProcessing={pipeline.pauseProcessing}
          resumeProcessing={pipeline.resumeProcessing}
          resetForNewRestore={pipeline.resetForNewRestore}
          zipMode={pipeline.zipMode}
          elapsedSeconds={pipeline.elapsedSeconds}
          speedMBs={pipeline.speedMBs}
          downloadAuditLog={pipeline.downloadAuditLog}
          downloadIssuesLog={pipeline.downloadIssuesLog}
          sessionFiles={pipeline.sessionFiles}
          sessionBytes={pipeline.sessionBytes}
          currentUsedFiles={pipeline.currentUsedFiles}
          currentUsedBytes={pipeline.currentUsedBytes}
          formatByteSize={pipeline.formatByteSize}
        />
        </fieldset>



      </div>

      {/* All modal overlays */}
      <ToolModals
        quotaAlert={pipeline.quotaAlert}
        setQuotaAlert={pipeline.setQuotaAlert}
        popupModal={pipeline.popupModal}
        setPopupModal={pipeline.setPopupModal}
        modalContext={pipeline.modalContext}
        setModalContext={pipeline.setModalContext}
        handleModalConfirm={pipeline.handleModalConfirm}
        showRestoreComplete={showRestoreComplete}
        restoreCompleteStats={frozenStats}
        onDownloadIssues={pipeline.downloadIssuesLog}
        onRestoreAnother={() => {
          setShowRestoreComplete(false)
          pipeline.resetForNewRestore()
        }}
        onRestoreCompleteDismiss={() => setShowRestoreComplete(false)}
        isGuest={!user}
        onSignIn={() => {
          void login().catch((error: unknown) => {
            pipeline.setPopupModal({
              title: "Could not sign in",
              message: error instanceof Error ? error.message : "Please try again or check your connection.",
              type: "error",
            })
          })
        }}
      />
    </AdBlockGate>
  )
}

// ---------------------------------------------------------------------------
// Default export — wraps everything in AuthProvider + toast container
// ---------------------------------------------------------------------------
export default function ToolWorkspace() {
  return (
    <AuthProvider>
      <ToolWorkspaceContent />
      <ToastContainer />
    </AuthProvider>
  )
}

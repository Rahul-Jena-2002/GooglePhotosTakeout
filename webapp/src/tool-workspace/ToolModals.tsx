import { useRef } from "react"
import {
  AlertDialog,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogTitle,
} from "../components/ui/alert-dialog"
import { Button } from "../components/ui/button"

interface ToolModalsProps {
  quotaAlert: { open: boolean; message: string } | null
  setQuotaAlert: (v: { open: boolean; message: string } | null) => void
  popupModal: { title: string; message: string; type: 'error' | 'warning' } | null
  setPopupModal: (v: { title: string; message: string; type: 'error' | 'warning' } | null) => void
  modalContext: 'source' | 'destination' | null
  setModalContext: (v: 'source' | 'destination' | null) => void
  handleModalConfirm: () => void
  showRestoreComplete: boolean
  restoreCompleteStats: { scanned: number; matched: number; needsReview: number; errors: number }
  onDownloadIssues: () => void
  onRestoreAnother: () => void
  onRestoreCompleteDismiss: () => void
  isGuest?: boolean
  onSignIn?: () => void
}

export function ToolModals({
  quotaAlert,
  setQuotaAlert,
  popupModal,
  setPopupModal,
  modalContext,
  setModalContext,
  handleModalConfirm,
  showRestoreComplete,
  restoreCompleteStats,
  onDownloadIssues,
  onRestoreAnother,
  onRestoreCompleteDismiss,
  isGuest,
  onSignIn,
}: ToolModalsProps) {
  const previousFocus = useRef<HTMLElement | null>(null)

  let title: string
  let description: string
  let dismissLabel = 'Dismiss'
  let action: { label: string; run: () => void } | undefined
  let dismiss: () => void
  let summary = false
  const hasFileIssues = restoreCompleteStats.needsReview > 0 || restoreCompleteStats.errors > 0

  if (popupModal) {
    title = popupModal.title
    description = popupModal.message
    dismiss = () => setPopupModal(null)
  } else if (modalContext) {
    const reading = modalContext === 'source'
    title = reading ? 'Allow access to the Takeout folder?' : 'Allow saving to the output folder?'
    description = reading
      ? 'TakeoutFix reads your photos and their JSON files to look for matches. Your original files stay unchanged.'
      : 'TakeoutFix saves restored copies and reports in this folder. If a filename is already in use, the tool picks a new name.'
    dismissLabel = 'Cancel'
    dismiss = () => setModalContext(null)
    action = { label: 'Grant access', run: handleModalConfirm }
  } else if (quotaAlert?.open) {
    title = 'Guest restore limit reached'
    description = quotaAlert.message
    dismiss = () => setQuotaAlert(null)
    if (isGuest && onSignIn) action = {
      label: 'Sign in with Google',
      run: () => {
        dismiss()
        onSignIn()
      },
    }
  } else if (showRestoreComplete) {
    title = 'Restore results'
    description = 'Check a few saved copies in your photo app and review any issues before importing your library. Interrupted runs can leave partial output.'
    dismissLabel = 'Review results'
    dismiss = onRestoreCompleteDismiss
    action = { label: 'Restore another archive', run: onRestoreAnother }
    summary = true
  } else {
    return null
  }

  return (
    <AlertDialog open onOpenChange={(open) => { if (!open) dismiss() }}>
      <AlertDialogContent
        className="max-h-[calc(100dvh-2rem)] w-[calc(100%-2rem)] max-w-md overflow-y-auto"
        onOpenAutoFocus={() => {
          previousFocus.current = document.activeElement instanceof HTMLElement ? document.activeElement : null
        }}
        onCloseAutoFocus={(event) => {
          event.preventDefault()
          const target = previousFocus.current
          if (summary) {
            const heading = document.getElementById('restore-activity-title') ?? document.getElementById('restore-workspace-heading')
            heading?.focus()
          } else if (target?.isConnected && target !== document.body && !target.matches(':disabled')) {
            target.focus()
          } else {
            document.getElementById('restore-workspace-heading')?.focus()
          }
        }}
      >
        <AlertDialogTitle>{title}</AlertDialogTitle>
        <AlertDialogDescription className="whitespace-pre-line leading-relaxed">{description}</AlertDialogDescription>
        {summary && (
          <dl className="grid grid-cols-2 gap-x-4 gap-y-3 border-y border-border py-3 text-sm">
            <div><dt>Scanned</dt><dd className="font-semibold tabular-nums">{restoreCompleteStats.scanned.toLocaleString()}</dd></div>
            <div><dt>Dates restored</dt><dd className="font-semibold tabular-nums">{restoreCompleteStats.matched.toLocaleString()}</dd></div>
            <div><dt>Needs review</dt><dd className="font-semibold tabular-nums">{restoreCompleteStats.needsReview.toLocaleString()}</dd></div>
            <div><dt>Errors</dt><dd className="font-semibold tabular-nums">{restoreCompleteStats.errors.toLocaleString()}</dd></div>
          </dl>
        )}
        <div className="flex flex-wrap justify-end gap-2">
          {summary && hasFileIssues && (
            <Button type="button" onClick={onDownloadIssues} className="btn-monochrome-secondary">
              Download issues report
            </Button>
          )}
          <AlertDialogCancel className={action && !summary ? 'btn-monochrome-secondary mt-0' : 'btn-monochrome-primary mt-0'}>
            {dismissLabel}
          </AlertDialogCancel>
          {action && (
            <Button type="button" onClick={action.run} className={summary ? 'btn-monochrome-secondary' : 'btn-monochrome-primary'}>
              {action.label}
            </Button>
          )}
        </div>
      </AlertDialogContent>
    </AlertDialog>
  )
}

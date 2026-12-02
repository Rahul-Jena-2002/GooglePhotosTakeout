import { useState, useEffect } from "react"
import { AuthProvider, useAuth } from "../../contexts/AuthContext"
import { Button } from "../../components/ui/button"
import { collection, query, where, orderBy, onSnapshot, type DocumentData } from "firebase/firestore"
import { db } from "../../firebase"
import { ToastContainer } from "../../components/ui/toast"
import { useToastStore } from "../../store/useToastStore"
import { transactionDisplay, transactionEnvironmentLabel, transactionStatusLabel } from "../../lib/billing/transactionDisplay"
import { billingPlanLabel, downloadPaymentReceipt } from "../../lib/billing/paymentReceipt"

const formatBytes = (bytes: number) => {
  if (bytes === 0) return '0 B'
  const k = 1024
  const sizes = ['B', 'KB', 'MB', 'GB', 'TB']
  const i = Math.floor(Math.log(bytes) / Math.log(k))
  return parseFloat((bytes / Math.pow(k, i)).toFixed(2)) + ' ' + sizes[i]
}

export function DashboardLoading() {
  return (
    <div className="mx-auto min-h-[70vh] w-full max-w-5xl space-y-5 px-6 py-16">
      <p role="status" className="text-sm text-muted-foreground">Loading your dashboard…</p>
      <div aria-hidden="true" className="space-y-5 motion-safe:animate-pulse">
        <div className="h-10 w-48 max-w-full rounded-md bg-muted" />
        <div className="h-32 rounded-md border border-border bg-muted" />
        <div className="h-64 rounded-md border border-border bg-muted" />
      </div>
    </div>
  )
}

function DashboardPageContent() {
  const { user, userData, loading, logout, login } = useAuth()

  const handleSignIn = async () => {
    try {
      await login()
    } catch {
      useToastStore.getState().addToast("Could not sign in. Please try again.", "error")
    }
  }

  if (loading) return <DashboardLoading />
  
  if (!user) {
    return (
      <section className="mx-auto min-h-[70vh] max-w-xl space-y-4 px-6 py-16">
        <h1 className="text-2xl font-semibold">Sign in to view your dashboard</h1>
        <p className="text-muted-foreground">
          Sign in to see your restore history and receipts. You can restore files as a guest.
        </p>
        <div className="flex flex-wrap items-center gap-4">
          <Button onClick={handleSignIn} className="btn-monochrome-primary min-h-11 rounded-md">
            Sign in with Google
          </Button>
          <a href="/tool" className="inline-flex min-h-11 items-center underline underline-offset-4">Open restore tool</a>
        </div>
      </section>
    )
  }

  const handleSignOut = async () => {
    try {
      await logout()
      if (typeof window !== 'undefined') window.location.href = "/"
    } catch (error) {
      const message = error instanceof Error && error.message.includes('restore is already open')
        ? 'Finish or cancel the active restore before signing out.'
        : 'Could not sign out. Check your connection and try again.'
      useToastStore.getState().addToast(message, "error")
    }
  }

  const account = userData?.uid === user.uid ? userData : null
  if (account?.suspended) {
    return (
      <section className="mx-auto min-h-[70vh] max-w-xl space-y-4 px-6 py-16">
        <h1 className="text-2xl font-semibold">Account suspended</h1>
        <p className="text-muted-foreground">
          This account cannot open the dashboard. Contact support for help with your account.
        </p>
        <div className="flex flex-wrap items-center gap-4">
          <a href="/support" className="inline-flex min-h-11 items-center underline underline-offset-4">Contact support</a>
          <Button onClick={handleSignOut} variant="outline" className="min-h-11">Sign out</Button>
        </div>
      </section>
    )
  }

  return <AccountDashboard key={user.uid} uid={user.uid} userData={account} />
}

type AccountData = ReturnType<typeof useAuth>
type Records = DocumentData[] | "loading" | "error"

function AccountDashboard({ uid, userData }: { uid: string; userData: AccountData["userData"] }) {
  const [activeTab, setActiveTab] = useState<"history" | "billing">("history")
  const [transactions, setTransactions] = useState<Records>("loading")
  const [history, setHistory] = useState<Records>("loading")
  useEffect(() => {
    const transactionQuery = query(collection(db, "transactions"), where("uid", "==", uid), orderBy("timestamp", "desc"))
    const historyQuery = query(collection(db, "recoveryHistory", uid, "sessions"), orderBy("timestamp", "desc"))
    const stopTransactions = onSnapshot(transactionQuery, snap => {
      setTransactions(snap.docs.map(doc => ({ ...doc.data(), id: doc.id })))
    }, () => setTransactions("error"))
    const stopHistory = onSnapshot(historyQuery, snap => {
      setHistory(snap.docs.map(doc => ({ ...doc.data(), id: doc.id })))
    }, () => setHistory("error"))
    return () => {
      stopTransactions()
      stopHistory()
    }
  }, [uid])

  const totalBytesVal = Math.max(
    userData?.usedBytes || 0,
    userData?.totalBytesProcessed || 0,
    userData?.lifetimeBytes || 0
  )
  const totalFilesVal = Math.max(
    userData?.usedFiles || 0,
    userData?.totalFilesProcessed || 0,
    userData?.lifetimeFiles || 0
  )

  const records = activeTab === "history" ? history : transactions
  const recordLabel = activeTab === "history" ? "restore history" : "billing records"

  return (
    <div className="mx-auto min-h-[70vh] max-w-5xl space-y-8 px-6 py-16">
      <header className="flex flex-wrap items-start justify-between gap-3 border-b border-border pb-5">
        <h1 className="min-w-0 break-words text-3xl font-semibold tracking-tight">Account dashboard</h1>
        <a href="/profile" className="inline-flex min-h-11 items-center underline underline-offset-4">Profile settings</a>
      </header>

      <section aria-labelledby="restore-usage-heading" className="space-y-4">
        <h2 id="restore-usage-heading" className="text-xl font-semibold">Restore usage</h2>
        <dl className="flex flex-wrap gap-x-10 gap-y-3">
          <div>
            <dt className="text-sm text-muted-foreground">Files processed</dt>
            <dd className="text-xl font-semibold tabular-nums">{totalFilesVal.toLocaleString()}</dd>
          </div>
          <div>
            <dt className="text-sm text-muted-foreground">Data processed</dt>
            <dd className="text-xl font-semibold tabular-nums">{formatBytes(totalBytesVal)}</dd>
          </div>
        </dl>
        <p className="text-sm text-muted-foreground">Your devices report these totals. Some activity may be missing.</p>
        <div className="flex flex-wrap items-center gap-x-5 gap-y-2">
          <a href="/tool" data-astro-reload className="btn-monochrome-primary inline-flex min-h-11 items-center rounded-md px-4 font-medium">Open restore tool</a>
          <a href="/download" className="inline-flex min-h-11 items-center underline underline-offset-4">Download desktop app</a>
        </div>
      </section>

      <section className="space-y-4 border-y border-border py-6" aria-labelledby="account-activity-heading">
        <h2 id="account-activity-heading" className="text-xl font-semibold">Account activity</h2>
        <div role="group" aria-label="Activity view" className="flex flex-wrap gap-2">
          <Button type="button" variant="outline" aria-pressed={activeTab === "history"}
            className={activeTab === "history" ? "btn-monochrome-primary" : "btn-monochrome-secondary"}
            onClick={() => setActiveTab("history")}>Restore history</Button>
          <Button type="button" variant="outline" aria-pressed={activeTab === "billing"}
            className={activeTab === "billing" ? "btn-monochrome-primary" : "btn-monochrome-secondary"}
            onClick={() => setActiveTab("billing")}>Billing</Button>
        </div>

        {records === "loading" ? (
          <div className="space-y-3">
            <p role="status" className="text-sm text-muted-foreground">Loading {recordLabel}…</p>
            <div aria-hidden="true" className="h-16 rounded-md border border-border bg-muted motion-safe:animate-pulse" />
          </div>
        ) : records === "error" ? (
          <p role="status" className="text-sm text-muted-foreground">Could not load {recordLabel}. Reload this page to try again.</p>
        ) : records.length === 0 ? (
          <p role="status" className="text-sm text-muted-foreground">No {recordLabel} yet.</p>
        ) : activeTab === "history" ? (
          <ul className="divide-y divide-border">
            {records.map(record => {
              const title = record.archiveName || record.title || "Takeout batch"
              const restored = record.matched ?? record.recovered ?? record.files ?? 0
              const totalFiles = record.filesProcessed ?? record.files ?? restored
              const bytes = record.bytesProcessed ?? record.bytes ?? 0
              const timestamp = record.timestamp || record.ts
              const date = record.date ? [record.date, record.time].filter(Boolean).join(", ")
                : timestamp ? new Date(timestamp).toLocaleString() : ""
              const source = typeof record.source === "string"
                ? record.source.toLowerCase().includes("desktop") ? "Desktop" : "Web" : undefined
              return (
                <li key={record.id} className="flex flex-wrap items-start justify-between gap-x-5 gap-y-1 py-3 text-sm">
                  <div className="min-w-0 break-words">
                    <p className="font-medium">{title}</p>
                    <p className="text-muted-foreground">{restored.toLocaleString()} of {totalFiles.toLocaleString()} files restored · {formatBytes(bytes)}</p>
                    {date && <p className="text-muted-foreground">{date}</p>}
                  </div>
                  <p className="min-w-0 break-words text-muted-foreground">
                    {[source, record.status || "Status unavailable"].filter(Boolean).join(" · ")}
                  </p>
                </li>
              )
            })}
          </ul>
        ) : (
          <ul className="divide-y divide-border">
            {records.map(tx => {
              const { amountLabel, canDownloadReceipt } = transactionDisplay(tx)
              return (
                <li key={tx.id} className="flex flex-wrap items-start justify-between gap-x-5 gap-y-2 py-3 text-sm">
                  <div className="min-w-0 break-words">
                    <p className="font-medium">TakeoutFix {billingPlanLabel(tx.plan)}</p>
                    {tx.approvedByAdmin && <p className="text-muted-foreground">Approved by {tx.approvedByAdmin}</p>}
                    <p className="text-muted-foreground">{new Date(tx.timestamp).toLocaleDateString()} · {tx.txId || tx.id}</p>
                    <p className="capitalize text-muted-foreground">
                      {[transactionStatusLabel(tx.status), transactionEnvironmentLabel(tx)].filter(Boolean).join(" · ")}
                    </p>
                  </div>
                  <div className="flex flex-wrap items-center gap-3">
                    <span className="font-medium">{amountLabel}</span>
                    {canDownloadReceipt && (
                      <Button type="button" variant="outline" onClick={() => downloadPaymentReceipt(tx)}>Download receipt</Button>
                    )}
                  </div>
                </li>
              )
            })}
          </ul>
        )}
      </section>

      <nav aria-label="Account help" className="flex flex-wrap items-center gap-x-6 gap-y-2 text-sm underline underline-offset-4">
        <a href="/support">Help center</a>
        <a href="/support?tab=new">Open a support ticket</a>
        <a href="/support?tab=tickets">My support tickets</a>
      </nav>
    </div>
  )
}

export default function DashboardPage() {
  return (
    <AuthProvider>
      <DashboardPageContent />
      <ToastContainer />
    </AuthProvider>
  )
}

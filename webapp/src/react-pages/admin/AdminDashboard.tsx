import { useEffect, useState } from "react"
import { Card, CardContent, CardHeader } from "../../components/ui/card"
import AdminLoading from "../../components/admin/layout/AdminLoading"
import {
  collection, query, where, orderBy, limit,
  getCountFromServer, onSnapshot, doc} from "firebase/firestore"
import { db } from "../../firebase"
import type { AdminData, AdminRole } from "../../contexts/AuthContext"
import { UserAvatar } from "../../components/common/UserAvatar"
import { summarizeRecentPayments } from "../../lib/billing/transactionDisplay"

const ROLE_LABEL: Record<AdminRole, string> = {
  SUPER_ADMIN: "Super Admin",
  ADMIN: "Admin",
  SUPPORT: "Support",
  MODERATOR: "Moderator",
  DEVELOPER: "Developer",
}

const formatBytes = (bytes: number) => {
  if (bytes === 0) return '0 B'
  const k = 1024
  const sizes = ['B', 'KB', 'MB', 'GB', 'TB']
  const i = Math.floor(Math.log(bytes) / Math.log(k))
  return parseFloat((bytes / Math.pow(k, i)).toFixed(2)) + ' ' + sizes[i]
}

export default function AdminDashboard() {
  const [kpi, setKpi] = useState<Record<'openTickets' | 'pendingReviews' | 'proUsers' | 'superUsers', number | null>>({
    openTickets: null, pendingReviews: null,
    proUsers: null, superUsers: null,
  })
  const [recentPayments, setRecentPayments] = useState<ReturnType<typeof summarizeRecentPayments> | null>()
  const [onlineAdmins, setOnlineAdmins] = useState<AdminData[]>([])
  const [activity, setActivity] = useState<any[]>([])
  const [loading, setLoading] = useState(true)
  const [globalStats, setGlobalStats] = useState<any>(null)

  useEffect(() => {
    // 1. Fetch KPI counts
    const fetchKpis = async () => {
      try {
        const usersRef = collection(db, "users")
        const ticketsRef = collection(db, "tickets")
        const reviewsRef = collection(db, "reviews")

        const results = await Promise.allSettled([
          getCountFromServer(query(ticketsRef, where("status", "==", "OPEN"))),
          getCountFromServer(query(reviewsRef, where("status", "==", "PENDING"))),
          getCountFromServer(query(usersRef, where("plan", "==", "pro"))),
          getCountFromServer(query(usersRef, where("plan", "==", "super"))),
        ])

        const count = (index: number) => {
          const result = results[index]
          return result?.status === 'fulfilled' ? result.value.data().count : null
        }
        setKpi({ openTickets: count(0), pendingReviews: count(1), proUsers: count(2), superUsers: count(3) })
      } catch (e) {
        console.error(e)
      } finally {
        setLoading(false)
      }
    }

    fetchKpis()

    // 2. Listen to successful transactions in real time.
    const qTx = query(collection(db, "transactions"), where("status", "==", "succeeded"))
    const unsubTx = onSnapshot(qTx, (snap) => {
      const transactions = snap.docs.map(d => {
        const transaction = d.data()
        return { ...transaction, timestamp: transaction.timestamp }
      })
      setRecentPayments(summarizeRecentPayments(transactions, Date.now()))
    }, () => setRecentPayments(null))

    // 3. Live online admins
    const unsubAdmins = onSnapshot(
      query(collection(db, "admins"), where("status", "in", ["online", "idle"])),
      (snap) => setOnlineAdmins(snap.docs.map(d => d.data() as AdminData)),
      (err) => console.error("Admins listener error:", err)
    )

    // 4. Live admin activity feed
    const qActivity = query(
      collection(db, "admin_activity"),
      orderBy("timestamp", "desc"),
      limit(8)
    )
    const unsubActivity = onSnapshot(qActivity, (snap) => {
      setActivity(snap.docs.map(d => ({ id: d.id, ...d.data() })))
    }, (err) => console.error("Activity feed error:", err))

    // 5. Listen to global platform stats
    const unsubGlobal = onSnapshot(doc(db, "platform_stats", "global"), (snap) => {
      if (snap.exists()) {
        setGlobalStats(snap.data())
      }
    }, console.error)

    return () => {
      unsubTx()
      unsubAdmins()
      unsubActivity()
      unsubGlobal()
    }
  }, [])

  const formatActivityTime = (ts: any) => {
    if (!ts) return "just now"
    const ms = ts.seconds ? ts.seconds * 1000 : ts
    const diff = Date.now() - ms
    
    if (diff < 60000) return "just now"
    if (diff < 3600000) return `${Math.floor(diff / 60000)}m ago`
    if (diff < 86400000) return `${Math.floor(diff / 3600000)}h ago`
    return new Date(ms).toLocaleDateString([], { month: "short", day: "numeric" })
  }

  return (
    <div className="flex h-full min-w-0 flex-col gap-4">
      <h1 className="text-2xl font-semibold tracking-tight text-foreground">Admin overview</h1>

      {/* Actionable KPI Row */}
      {loading ? (
        <AdminLoading message="Loading dashboard" />
      ) : (
        <div className="flex flex-col flex-1 min-h-0 gap-6">
          <dl className="grid shrink-0 grid-cols-2 gap-3 lg:grid-cols-4">
            {[
              { label: "Open Tickets", val: kpi.openTickets ?? "Unavailable" },
              { label: "Pending Reviews", val: kpi.pendingReviews ?? "Unavailable" },
              { label: "Live payments (24h)", val: recentPayments?.[0].paidCount ?? (recentPayments === null ? "Unavailable" : "Loading") },
              { label: "Reported Files Restored", val: Number.isSafeInteger(globalStats?.filesRestored) && globalStats.filesRestored >= 0 ? globalStats.filesRestored.toLocaleString() : "Unavailable" },
              { label: "Reported Data Processed", val: Number.isSafeInteger(globalStats?.bytesProcessed) && globalStats.bytesProcessed >= 0 ? formatBytes(globalStats.bytesProcessed) : "Unavailable" },
              { label: "Online Admins", val: onlineAdmins.length },
              { label: "Pro Users", val: kpi.proUsers ?? "Unavailable" },
              { label: "Super Users", val: kpi.superUsers ?? "Unavailable" },
            ].map(kpiItem => (
              <Card key={kpiItem.label} className="min-w-0 space-y-2 p-3 shadow-none sm:p-4">
                <dt className="text-sm font-medium leading-snug text-muted-foreground">{kpiItem.label}</dt>
                <dd className="break-words text-lg font-semibold tabular-nums text-foreground">{kpiItem.val}</dd>
              </Card>
            ))}
          </dl>
          <p className="text-sm text-muted-foreground">Restored file counts and processed data totals come from app reports and may be incomplete.</p>

          <div className="grid items-start gap-4 xl:grid-cols-[minmax(0,1fr)_minmax(0,1fr)_minmax(0,1.25fr)]">
            {/* Online Admins */}
            <Card className="min-w-0 shadow-none">
              <CardHeader className="border-b border-border px-4 py-3">
                <h2 className="text-sm font-semibold text-foreground">Online admins</h2>
              </CardHeader>
              <CardContent className="p-0">
                {onlineAdmins.length === 0 ? (
                  <div className="px-4 py-4 text-sm text-muted-foreground">No admins currently online</div>
                ) : (
                  <div className="divide-y divide-border">
                    {onlineAdmins.map((a) => (
                      <div key={a.uid} className="flex flex-wrap items-center gap-3 px-4 py-3">
                        <div className="shrink-0">
                          <UserAvatar src={a.photoURL} name={a.displayName} className="w-8 h-8" />
                        </div>
                        <div className="flex-1 min-w-0">
                          <div className="break-words text-sm font-medium text-foreground">{a.displayName}</div>
                          <div className="text-xs text-muted-foreground">{ROLE_LABEL[a.role]}</div>
                        </div>
                        <div className="text-xs capitalize text-muted-foreground">
                          {a.status}
                        </div>
                      </div>
                    ))}
                  </div>
                )}
              </CardContent>
            </Card>

            <Card className="min-w-0 shadow-none">
              <CardHeader className="border-b border-border px-4 py-3">
                <h2 className="text-sm font-semibold text-foreground">Live payments</h2>
              </CardHeader>
              <CardContent className="px-4 py-2">
                {recentPayments === undefined ? <p role="status" className="text-sm text-muted-foreground">Loading payments</p>
                  : recentPayments === null ? <p role="status" className="text-sm text-muted-foreground">Payment data is unavailable.</p>
                  : (
                    <dl className="divide-y divide-border text-sm">
                      {recentPayments.map(({ paidCount, unverifiedCount }, index) => (
                        <div key={index} className="flex flex-wrap items-baseline justify-between gap-x-3 gap-y-1 py-2">
                          <dt className="text-muted-foreground">{index === 0 ? "Last 24 hours" : <>{index * 24} to {(index + 1) * 24} hours ago</>}</dt>
                          <dd className="text-right text-foreground">
                            <span className="font-semibold tabular-nums">{paidCount}</span>
                            {unverifiedCount > 0 && <span className="ml-2 text-xs text-muted-foreground">({unverifiedCount} unverified)</span>}
                          </dd>
                        </div>
                      ))}
                    </dl>
                  )}
              </CardContent>
            </Card>

            {/* Activity Feed */}
            <Card className="min-w-0 shadow-none">
              <CardHeader className="border-b border-border px-4 py-3">
                <h2 className="text-sm font-semibold text-foreground">Admin activity</h2>
              </CardHeader>
              <CardContent className="p-0">
                {activity.length === 0 ? (
                  <div className="px-4 py-4 text-sm text-muted-foreground">No recent admin activity</div>
                ) : (
                  <div className="divide-y divide-border">
                    {activity.map((a) => (
                      <div key={a.id} className="px-4 py-3">
                        <div className="flex-1 min-w-0">
                          <div className="break-words text-sm text-foreground">{a.description}</div>
                          <div className="mt-1 flex flex-wrap items-baseline justify-between gap-x-3 gap-y-1 text-xs text-muted-foreground">
                            <span>{a.actorName} ({ROLE_LABEL[a.actorRole as AdminRole] || a.actorRole})</span>
                            <span className="font-mono">{formatActivityTime(a.timestamp)}</span>
                          </div>
                        </div>
                      </div>
                    ))}
                  </div>
                )}
              </CardContent>
            </Card>
          </div>
        </div>
      )}
    </div>
  )
}

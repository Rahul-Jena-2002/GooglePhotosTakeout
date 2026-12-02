import { useEffect, useState } from "react"
import { collection, onSnapshot, doc, type DocumentData } from "firebase/firestore"
import { db } from "../../firebase"
import { Chart } from "../../components/ui/chart"
import { Card, CardContent, CardHeader, CardTitle, CardDescription } from "../../components/ui/card"
import { accountGrowth, dailyRecoveries } from "./statisticsDates"
import AdminLoading from "../../components/admin/layout/AdminLoading"

// Helper to format bytes to human-readable size
const formatBytes = (bytes: number) => {
  if (bytes === 0) return '0 B'
  const k = 1024
  const sizes = ['B', 'KB', 'MB', 'GB', 'TB']
  const i = Math.max(0, Math.min(sizes.length - 1, Math.floor(Math.log(bytes) / Math.log(k))))
  return parseFloat((bytes / Math.pow(k, i)).toFixed(2)) + ' ' + sizes[i]
}

export default function AdminStatistics() {
  const [users, setUsers] = useState<DocumentData[]>([])
  const [recoveries, setRecoveries] = useState<DocumentData[]>([])
  const [globalStats, setGlobalStats] = useState<DocumentData | null>(null)
  const [loading, setLoading] = useState(true)
  const [loadError, setLoadError] = useState(false)
  const [loadAttempt, setLoadAttempt] = useState(0)

  useEffect(() => {
    let active = true
    const pending = new Set(["users", "recoveries", "global"])
    const markLoaded = (source: string) => {
      pending.delete(source)
      if (pending.size === 0) setLoading(false)
    }
    const handleLoadError = () => {
      if (!active) return
      setLoadError(true)
      setLoading(false)
    }
    const unsubUsers = onSnapshot(collection(db, "users"), (snap) => {
      if (!active) return
      setUsers(snap.docs.map(d => d.data()))
      markLoaded("users")
    }, handleLoadError)

    const unsubRecoveries = onSnapshot(collection(db, "recoveries"), (snap) => {
      if (!active) return
      setRecoveries(snap.docs.map(d => d.data()))
      markLoaded("recoveries")
    }, handleLoadError)

    const unsubGlobal = onSnapshot(doc(db, "platform_stats", "global"), (snap) => {
      if (!active) return
      setGlobalStats(snap.data() ?? null)
      markLoaded("global")
    }, handleLoadError)

    return () => {
      active = false
      unsubUsers()
      unsubRecoveries()
      unsubGlobal()
    }
  }, [loadAttempt])

  if (loading) return <AdminLoading message="Loading platform statistics…" />

  if (loadError) return (
    <div className="space-y-3">
      <h1 className="text-2xl font-bold text-foreground">Platform Statistics</h1>
      <p role="alert" className="text-sm text-muted-foreground">Could not load platform statistics.</p>
      <button type="button" className="rounded-md border border-border px-3 py-2 text-sm font-medium text-foreground hover:bg-muted" onClick={() => {
        setLoading(true)
        setLoadError(false)
        setLoadAttempt(attempt => attempt + 1)
      }}>Retry</button>
    </div>
  )

  // --- Calculations ---

  // 1. Account records
  const totalUsers = users.length

  // 2. Average Scan Size
  const sizes = recoveries.map(rec => rec.bytesProcessed).filter(bytes => typeof bytes === 'number' && Number.isSafeInteger(bytes) && bytes >= 0)
  const avgBytes = sizes.length ? sizes.reduce((sum, bytes) => sum + bytes, 0) / sizes.length : 0
  const avgScanSizeStr = sizes.length ? formatBytes(avgBytes) : "—"

  const filesScanned: unknown = globalStats?.filesScanned
  const filesRestored: unknown = globalStats?.filesRestored
  const totalFiles = typeof filesRestored === 'number' && Number.isSafeInteger(filesRestored) && filesRestored >= 0
    ? filesRestored : null
  const matchRate = typeof filesScanned === 'number' && Number.isSafeInteger(filesScanned) && filesScanned > 0 && totalFiles != null
    ? (totalFiles / filesScanned) * 100 : null

  // 5. Aggregate Cards Data
  const statsSummary = [
    { label: "Account Records", val: totalUsers.toLocaleString(), desc: "Accounts in the loaded records" },
    { label: "Avg. Reported Size", val: avgScanSizeStr, desc: "Average of records with a valid byte count" },
    { label: "Reported Match Rate", val: matchRate != null ? `${matchRate.toFixed(1)}%` : "—", desc: "Client-reported totals; not independently verified" },
    { label: "Reported Files Restored", val: totalFiles != null ? totalFiles.toLocaleString() : "—", desc: "Client-reported total; not independently verified" },
  ]

  const recoveriesChartData = dailyRecoveries(recoveries)
  const userGrowthChartData = accountGrowth(users)

  return (
    <div className="space-y-8 text-foreground">
      
      {/* Header */}
      <div>
        <h1 className="text-2xl font-bold tracking-tight">Platform Statistics</h1>
        <p className="mt-1 text-sm text-muted-foreground">Account growth and reported restoration activity.</p>
      </div>

      {/* Aggregate Cards */}
      <div className="grid grid-cols-2 lg:grid-cols-4 gap-4">
        {statsSummary.map(stat => (
          <Card key={stat.label} className="shadow-none">
            <CardHeader className="p-4 pb-2">
              <CardTitle className="text-sm font-medium text-muted-foreground">{stat.label}</CardTitle>
            </CardHeader>
            <CardContent className="p-4 pt-0">
              <div className="text-2xl font-semibold tabular-nums">{stat.val}</div>
              <div className="mt-1 text-xs text-muted-foreground">{stat.desc}</div>
            </CardContent>
          </Card>
        ))}
      </div>

      {/* Chart Section */}
      <div className="grid lg:grid-cols-2 gap-6">
        
        {/* Recoveries Chart */}
        <Card className="flex min-w-0 flex-col shadow-none">
          <CardHeader>
            <h2 className="text-base font-semibold">Daily recoveries</h2>
            <CardDescription>Client-reported recovery records from the last seven days.</CardDescription>
          </CardHeader>
          <CardContent className="p-5 pt-0 flex-grow">
            <Chart data={recoveriesChartData} unit="Recoveries" />
          </CardContent>
        </Card>

        {/* User Signups Chart */}
        <Card className="flex min-w-0 flex-col shadow-none">
          <CardHeader>
            <h2 className="text-base font-semibold">Registered accounts</h2>
            <CardDescription>Cumulative account records by month. Records without a valid date are omitted.</CardDescription>
          </CardHeader>
          <CardContent className="p-5 pt-0 flex-grow">
            <Chart data={userGrowthChartData} unit="Accounts" />
          </CardContent>
        </Card>

      </div>
    </div>
  )
}

import { useState, useEffect } from "react"
import { db } from "../../firebase"
import { collection, getCountFromServer, getDocs, deleteDoc } from "firebase/firestore"
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "../../components/ui/card"
import { Button } from "../../components/ui/button"
import { Sliders, Trash2, Database, ShieldAlert, Cpu } from "lucide-react"
import { useToastStore } from "../../store/useToastStore"

export default function AdminDev() {
  const [dbStats, setDbStats] = useState<{ recoveries: number | null; activeSessions: number | null }>({ recoveries: null, activeSessions: null })
  const [loading, setLoading] = useState(false)
  const [sysMemory, setSysMemory] = useState("0 MB")

  useEffect(() => {
    let mounted = true
    void Promise.allSettled([
      getCountFromServer(collection(db, "recoveries")),
      getCountFromServer(collection(db, "active_sessions")),
    ]).then(([recoveries, activeSessions]) => {
      if (!mounted) return
      setDbStats(previous => ({
        recoveries: recoveries.status === "fulfilled" ? recoveries.value.data().count : null,
        activeSessions: previous.activeSessions ??
          (activeSessions.status === "fulfilled" ? activeSessions.value.data().count : null),
      }))
    })

    // Read local browser memory usage if supported
    if ((performance as any).memory) {
      const heap = Math.round((performance as any).memory.usedJSHeapSize / (1024 * 1024))
      setSysMemory(`${heap} MB`)
    } else {
      setSysMemory("Not supported by browser")
    }

    return () => { mounted = false }
  }, [])

  const handleClearRestoreSessions = async () => {
    if (!window.confirm("Clear all restore session records? Restores in progress can write new records.")) return
    setLoading(true)
    try {
      const sessSnap = await getDocs(collection(db, "active_sessions"))
      const promises = sessSnap.docs.map(d => deleteDoc(d.ref))
      await Promise.all(promises)
      setDbStats(prev => ({ ...prev, activeSessions: 0 }))
      useToastStore.getState().addToast("Restore session records cleared.", "success")
    } catch {
      useToastStore.getState().addToast("Could not clear every restore session record.", "error")
    } finally {
      setLoading(false)
    }
  }

  return (
    <div className="w-full min-w-0 space-y-6">
      <div className="flex items-center justify-between pb-4 border-b border-zinc-900">
        <div>
          <h1 className="text-xl font-bold text-white tracking-tight flex items-center gap-2">
            <Sliders className="w-5 h-5 text-emerald-400" /> Developer Options
          </h1>
          <p className="text-xs text-zinc-500 font-medium mt-1">
            Inspect restore telemetry and browser memory.
          </p>
        </div>
      </div>

      <Card className="bg-[#0A0A0A] border-zinc-900 shadow-xl">
        <CardHeader className="border-b border-zinc-900/50 p-4">
          <CardTitle className="text-xs font-bold uppercase tracking-wider text-zinc-400 flex items-center gap-1.5">
            <Database className="w-4 h-4 text-emerald-400" /> Database & Diagnostics
          </CardTitle>
          <CardDescription className="text-[10px] text-zinc-600">Firestore record counts and tab heap</CardDescription>
        </CardHeader>
        <CardContent className="p-4 space-y-3.5">
          <div className="grid grid-cols-2 gap-4">
            <div className="p-3 bg-zinc-950/40 border border-zinc-900/50 rounded-lg text-center">
              <div className="text-[10px] font-bold text-zinc-500 uppercase tracking-wider">Total Recoveries</div>
              <div className="text-lg font-black text-white mt-1">{dbStats.recoveries ?? "Unavailable"}</div>
            </div>
            <div className="p-3 bg-zinc-950/40 border border-zinc-900/50 rounded-lg text-center">
              <div className="text-[10px] font-bold text-zinc-500 uppercase tracking-wider">Restore Session Records</div>
              <div className="text-lg font-black text-white mt-1">{dbStats.activeSessions ?? "Unavailable"}</div>
            </div>
          </div>

          <div className="flex justify-between items-center text-[10px] border-t border-zinc-900 pt-3">
            <span className="text-zinc-500 font-bold uppercase flex items-center gap-1"><Cpu className="w-3.5 h-3.5 text-zinc-500" /> Browser Heap</span>
            <span className="font-mono text-zinc-300 font-bold">{sysMemory}</span>
          </div>
        </CardContent>
      </Card>

      {/* Dangerous Operations Card */}
      <Card className="bg-[#0A0A0A] border-zinc-900 shadow-xl">
        <CardHeader className="border-b border-zinc-900/50 p-4">
          <CardTitle className="text-xs font-bold uppercase tracking-wider text-zinc-400 flex items-center gap-1.5">
            <ShieldAlert className="w-4 h-4 text-rose-500" /> Danger Zone
          </CardTitle>
          <CardDescription className="text-[10px] text-zinc-600">Removes restore telemetry records from Firestore</CardDescription>
        </CardHeader>
        <CardContent className="p-4 flex gap-4">
          <Button
            disabled={loading}
            onClick={handleClearRestoreSessions}
            className="px-4 py-2 bg-rose-500/10 border border-rose-500/20 text-rose-400 hover:bg-rose-500 hover:text-white rounded-lg text-xs font-bold transition-all duration-150 flex items-center gap-1.5 disabled:opacity-40"
          >
            <Trash2 className="w-3.5 h-3.5" /> Clear restore session records
          </Button>
        </CardContent>
      </Card>
    </div>
  )
}

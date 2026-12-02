/**
 * useToolPipeline — all processing engine state and logic for the TakeoutFix workspace.
 * Extracted from ToolWorkspace.tsx to keep that file focused on layout/routing only.
 */
// Tool pipeline hook for TakeoutFix workspace
import React, { useRef, useEffect, useState } from "react"
import { useAuth } from "../contexts/AuthContext"
import { useToolStore } from "../store/useToolStore"
import { useToastStore } from "../store/useToastStore"
import { sanitizeFilename, findMatchingJsonName } from "../services/restoration/MetadataMatcher"
import { safeParseJson, parseMediaSidecar, MAX_RESTORE_SIDECAR_BYTES } from "../services/restoration/TakeoutSidecar"
// ZipMetadataMatcher is used via normalizeZipPath only (findMatchingJsonNameForZip resolved during scan phase)
import { isSupportedImageFormat } from "../services/restoration/DeepExifRestorer"
import { isVideoFilename } from "../services/restoration/VideoMetadataRestorer"
import { getUniqueFileHandle } from "../services/restoration/outputFile"
import { reserveZipPath } from "../services/restoration/zipPathSafety"
import { db } from "../firebase"
import { doc, setDoc, increment, addDoc, collection } from "firebase/firestore"
import { indexedDbService } from "../lib/indexedDbService"
import { acquireRestoreLock, withRestoreLock } from "../lib/restoreLock"
// piexifjs eliminated in favor of 100% WebAssembly ExifTool
import { SessionManager, canManageSession, hasCompleteSessionScan, type ActiveSession, type FileRecord } from "../lib/SessionManager"
import { WorkerPool } from "../lib/WorkerPool"
import type { ZipReader as ZipSourceReader } from "@zip.js/zip.js"
import { useSettingsStore } from "../store/useSettingsStore";
import { normalizeZipPath } from "../services/restoration/ZipMetadataMatcher"
import { generateSyncBatContent, generateSyncShContent } from "../services/restoration/WindowsDateSyncScript"
import { getGuestUsage, ensureGuestUsageLoaded, recordGuestUsage, guestQuotaDecision, GUEST_MAX_FILES } from "./guestQuota"
import { pendingUsageKey, pendingUsageKeys, flushUnstoredUsage, recoverAccountBatches, UsageCheckpoints, PendingZipUsage, type UnstoredUsage } from "./pendingUsage"
import { applyUsageBatch } from "./usageBatch"
import { restoreFileReservation, restoreMemoryBudget } from "./restoreMemoryBudget"
import { useRestoreReports } from "./useRestoreReports"
import { queryHandlePermission, saveHandles } from "../lib/handleStore"

// ---------------------------------------------------------------------------
// Shared constants / helpers (also exported so RestorePanel can import them)
// ---------------------------------------------------------------------------
export type LogEntry = {
  level: string;
  msg?: string;
  path?: string[];
  filename?: string;
  action?: string;
  output?: string;
}


// ---------------------------------------------------------------------------
// Hook
// ---------------------------------------------------------------------------
type TimestampCatalogEntry = { path: string; epoch: number };

export function useToolPipeline() {
  const [elapsedSeconds, setElapsedSeconds] = useState<number>(0);
  const [speedMBs, setSpeedMBs] = useState<string>("0.0");

  const { user, userData, refreshUserData, enablePricingAndPayments, isFreePromoActive, tierThresholds } = useAuth()
  const currentUserUidRef = useRef<string | null>(null)
  currentUserUidRef.current = user?.uid || null

  const isPassExpired = userData?.plan === 'recovery_pass' && userData?.expiresAt && Date.now() >= userData.expiresAt;
  const savedPlan: string | undefined = userData?.plan;
  const plan = !user ? 'guest' : ((savedPlan === 'guest' || (savedPlan === 'recovery_pass' && isPassExpired)) ? 'free' : (savedPlan || 'free'));

  const getUserBytes = (u: Record<string, unknown> | null | undefined) => {
    if (!u) return 0;
    const usedBytes = typeof u.usedBytes === 'number' ? u.usedBytes : 0;
    const totalBytesProcessed = typeof u.totalBytesProcessed === 'number' ? u.totalBytesProcessed : 0;
    const lifetimeBytes = typeof u.lifetimeBytes === 'number' ? u.lifetimeBytes : 0;
    return Math.max(usedBytes, totalBytesProcessed, lifetimeBytes);
  }

  const getUserFiles = (u: Record<string, unknown> | null | undefined) => {
    if (!u) return 0;
    const usedFiles = typeof u.usedFiles === 'number' ? u.usedFiles : 0;
    const totalFilesProcessed = typeof u.totalFilesProcessed === 'number' ? u.totalFilesProcessed : 0;
    const lifetimeFiles = typeof u.lifetimeFiles === 'number' ? u.lifetimeFiles : 0;
    const recorded = Math.max(totalFilesProcessed, usedFiles, lifetimeFiles);
    return recorded;
  }

  const guestUsage = !user ? getGuestUsage() : { files: 0, bytes: 0 };
  const currentUsedFiles = !user ? guestUsage.files : getUserFiles(userData as unknown as Record<string, unknown>);
  const currentUsedBytes = !user ? guestUsage.bytes : getUserBytes(userData as unknown as Record<string, unknown>);

  // Enforce tierThresholds when enablePricingAndPayments is enabled (and no active free promo / admin override)
  const unlimitedOverride = !enablePricingAndPayments || isFreePromoActive || Boolean((userData as any)?.unlimited) || Boolean((userData as any)?.isFreeUnlimited) || Boolean((userData as any)?.isAdmin);
  const isFreeUnlimited = Boolean(user) && unlimitedOverride;
  const activeTier = tierThresholds?.[plan] ?? tierThresholds?.free;
  const limitFiles = !user
    ? GUEST_MAX_FILES
    : (unlimitedOverride || !activeTier || activeTier.maxFiles <= 0 ? Infinity : activeTier.maxFiles);
  const limitBytes = !user || unlimitedOverride || !activeTier || activeTier.maxSizeMB <= 0
    ? Infinity
    : activeTier.maxSizeMB * 1024 * 1024;

  const formatByteSize = (bytes: number) => {
    if (bytes === Infinity) return "Unlimited";
    if (bytes <= 0) return "0.0 MB";
    if (bytes >= 1024 * 1024 * 1024) {
      const gb = bytes / (1024 * 1024 * 1024);
      return gb % 1 === 0 ? `${gb.toFixed(0)} GB` : `${gb.toFixed(2)} GB`;
    }
    return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  };

  const [, setTimeTick] = useState(0)

  const {
    takeoutFolder,
    setTakeoutFolder,
    outputFolder,
    setOutputFolder,
    isProcessing,
    setIsProcessing,
    progress,
    setProgress,
    restoreStatus,
    setRestoreStatus,
    stats,
    setStats,
    logs,
    setLogs,
    quotaAlert,
    setQuotaAlert
  } = useToolStore()

  const [isPaused, setIsPaused] = useState(false)
  const isPausedRef = useRef(false)

  const [useDeepExif, setUseDeepExif] = useState(false)
  const useDeepExifRef = useRef(false)

  const [zipMode, setZipMode] = useState(false)
  const zipModeRef = useRef(false)
  const currentZipWriterRef = useRef<any>(null)
  const currentZipBlobWriterRef = useRef<any>(null)
  const currentZipBytesRef = useRef<number>(0)
  const currentZipPartRef = useRef<number>(1)
  const pendingZipUsageRef = useRef(new PendingZipUsage())
  const pendingGuestZipUsageRef = useRef(new PendingZipUsage())

  // Concurrency processing pool implementation
  const [maxWorkers, setMaxWorkers] = useState(1)
  const maxWorkersRef = useRef(1)
  useEffect(() => {
    maxWorkersRef.current = maxWorkers
  }, [maxWorkers])
  const [activeWorkersCount, setActiveWorkersCount] = useState(0)
  const [popupModal, setPopupModal] = useState<{ title: string; message: string; type: 'error' | 'warning' } | null>(null)

  const isProcessingRef = useRef(false)
  const logContainerRef = useRef<HTMLDivElement>(null)
  const startTimeRef = useRef<number>(0)

  // Quota session trackers
  const sessionBytesRef = useRef(0)
  const sessionFilesRef = useRef(0)
  const checkpointsRef = useRef(new UsageCheckpoints())
  const checkpointUsageRef = useRef<() => void>(() => {})
  const commitSessionUsageRef = useRef(commitSessionUsage)
  commitSessionUsageRef.current = commitSessionUsage
  const [sessionBytes, setSessionBytes] = useState(0)
  const [sessionFiles, setSessionFiles] = useState(0)

  // Buffers for batching UI updates to prevent freezing
  const statsBuffer = useRef({ scanned: 0, matched: 0, unmatched: 0, exifFailed: 0, errors: 0, total: 0 })
  const totalBytesRef = useRef<number>(0)
  const logsBuffer = useRef<LogEntry[]>([])
  const flushLogs = (extra: LogEntry[] = []) => {
    const pending = logsBuffer.current
    logsBuffer.current = []
    if (pending.length || extra.length) {
      setLogs(prev => [...prev, ...pending, ...extra].slice(-400))
    }
  }
  const fileBuffer = useRef<string>("Waiting to start...")
  const progressBuffer = useRef<number>(0)
  const flushInterval = useRef<number | null>(null)

  const sessionIdRef = useRef<string | null>(null)
  const historySessionIdRef = useRef<string | null>(null)
  const totalSessionBytesRef = useRef<number>(0)
  const lastCommitTimeRef = useRef<number>(0)
  const currentSessionRef = useRef<ActiveSession | null>(null)
  const { appendReportLine, resetReports, downloadAuditLog, downloadIssuesLog, finalizeReports } = useRestoreReports(currentSessionRef);
  const usageOwnerUidRef = useRef<string | null>(null)
  const cancelForAccountChangeRef = useRef<(() => Promise<void>) | null>(null)

  // local drag-and-drop / zip processing states
  const [zipFile, setZipFile] = useState<File | null>(null)
  const [isDragOver, setIsDragOver] = useState(false)
  const [takeoutLock, setTakeoutLock] = useState(false)
  const [outputLock, setOutputLock] = useState(false)
  const [takeoutFolderStructure] = useState<any>(null)
  const [zipFilesList] = useState<any[]>([])
  const [modalContext, setModalContext] = useState<'source' | 'destination' | null>(null)
  const [pendingFolderHandle, setPendingFolderHandle] = useState<FileSystemDirectoryHandle | null>(null)

  const handleDragOver = (e: React.DragEvent<HTMLElement>) => {
    e.preventDefault()
    setIsDragOver(true)
  }

  const handleDragLeave = () => {
    setIsDragOver(false)
  }

  const handleDrop = async (e: React.DragEvent<HTMLElement>) => {
    e.preventDefault()
    setIsDragOver(false)

    const items = e.dataTransfer.items
    if (!items || items.length === 0) return

    const item = items[0]
    try {
      if (item.kind === 'file') {
        const extendedItem = item as DataTransferItem & { getAsFileSystemHandle?: () => Promise<FileSystemHandle | null> }
        if (typeof extendedItem.getAsFileSystemHandle === 'function') {
          const handle = await extendedItem.getAsFileSystemHandle()
          if (handle) {
            if (handle.kind === 'directory') {
              setTakeoutFolder(handle as FileSystemDirectoryHandle)
              setZipFile(null)
            } else if (handle.kind === 'file') {
              const file = item.getAsFile()
              if (file && file.name.endsWith('.zip')) {
                setZipFile(file)
                setTakeoutFolder(null)
              }
            }
          }
        } else {
          const file = item.getAsFile()
          if (file && file.name.endsWith('.zip')) {
            setZipFile(file)
            setTakeoutFolder(null)
          }
        }
      }
    } catch {
      console.error("Could not open a dropped item.")
    }
  }

  // resilient sessions
  const [pendingSession, setPendingSession] = useState<ActiveSession | null>(null)
  const [logTab, setLogTab] = useState<'all' | 'restored' | 'errors' | 'skipped' | 'exif'>('all')

  const sessionManagerRef = useRef<SessionManager>(new SessionManager())
  const workerPoolRef = useRef<WorkerPool | null>(null)
  const inFlightTasksRef = useRef(new Set<Promise<void>>())
  const pipelineGenerationRef = useRef(0)
  const startupTaskRef = useRef<Promise<void> | null>(null)
  const restoreLockReleaseRef = useRef<(() => void) | null>(null)
  const restoreLockPendingRef = useRef(false)
  const pipelineLaunchedRef = useRef(false)
  const cancellingRef = useRef(false)
  const disposedRef = useRef(false)
  const resumeNextRef = useRef<(() => void) | null>(null)
  const retryPendingUsageRef = useRef<(() => void) | null>(null)
  const unstoredUsageRef = useRef<UnstoredUsage[]>([])
  const journalFlushRef = useRef<Promise<void> | null>(null)
  const usageRecoveryRunningRef = useRef(false)
  const usageRecoveryRequestedRef = useRef(false)
  const syncingUsageKeysRef = useRef(new Set<string>())

  const releaseRestoreLock = () => {
    const release = restoreLockReleaseRef.current
    release?.()
    restoreLockReleaseRef.current = null
    pipelineLaunchedRef.current = false
    if (release && !disposedRef.current) window.setTimeout(() => retryPendingUsageRef.current?.(), 0)
  }

  const lockRestore = async () => {
    if (restoreLockPendingRef.current || restoreLockReleaseRef.current) throw new Error('A restore is already open in this tab.')
    restoreLockPendingRef.current = true
    let release: () => void
    try {
      release = await acquireRestoreLock(navigator.locks)
    } finally {
      restoreLockPendingRef.current = false
    }
    if (disposedRef.current) {
      release()
      throw new Error('The restore workspace is no longer open.')
    }
    restoreLockReleaseRef.current = release
  }

  // Calculate optimal threads based on hardwareConcurrency, device memory, and headroom
  const getOptimalThreadCount = () => {
    const isMobile = /Mobi|Android|iPhone|iPad/i.test(navigator.userAgent);
    const cores = navigator.hardwareConcurrency || 2;
    let mem = 4;
    if ('deviceMemory' in navigator) {
      mem = (navigator as unknown as { deviceMemory: number }).deviceMemory || 4;
    }

    // Each worker loads the WebAssembly metadata engine. Keep headroom for the
    // browser, archive reader, and output buffers instead of saturating every core.
    const memoryWorkers = mem >= 8 ? 4 : mem >= 4 ? 2 : 1;
    const cpuWorkers = Math.max(1, Math.floor(cores / 2));
    return Math.min(memoryWorkers, cpuWorkers, isMobile ? 2 : 4);
  };

  useEffect(() => {
    disposedRef.current = false
    const initTelemetryAndSession = async () => {
      // Always calculate optimal thread count dynamically to respect hardware capabilities
      const optimal = getOptimalThreadCount();
      setMaxWorkers(optimal);

      // Clean up any stale persisted custom selections to ensure dynamic behavior is maintained
      await indexedDbService.remove('telemetry', 'takeoutfix_max_workers').catch(() => {});

      // 2. Check for pending crashed/interrupted session
      try {
        const active = await sessionManagerRef.current.getActiveSession();
        if (active) setPendingSession(active);
      } catch (error) {
        console.error("Could not check for interrupted restores");
        useToastStore.getState().addToast("Could not check saved restores. Check browser storage before starting a new run.", "error", 10000);
      }
    };
    initTelemetryAndSession();

    const handleBeforeUnload = (e: BeforeUnloadEvent) => {
      if (isProcessingRef.current) {
        e.preventDefault()
        e.returnValue = ''
        void commitSessionUsageRef.current().catch(() => console.error('Could not save usage before leaving'))
      }
    }

    // Restore output handle when re-grant banner succeeds
    const handleRestoreOutput = (e: Event) => {
      const handle = (e as CustomEvent<FileSystemDirectoryHandle>).detail
      if (handle) setOutputFolder(handle)
    }

    // SW background sync: flush pending Firestore usage when reconnected after offline
    const handleFlushUsage = () => { void commitSessionUsageRef.current().catch(() => console.error('Could not flush usage')) }

    window.addEventListener('beforeunload', handleBeforeUnload)
    window.addEventListener('takeoutfix-restore-output', handleRestoreOutput)
    window.addEventListener('takeoutfix-flush-usage', handleFlushUsage)

    return () => {
      disposedRef.current = true
      pipelineGenerationRef.current++
      isProcessingRef.current = false
      window.removeEventListener('beforeunload', handleBeforeUnload)
      window.removeEventListener('takeoutfix-restore-output', handleRestoreOutput)
      window.removeEventListener('takeoutfix-flush-usage', handleFlushUsage)
      if (flushInterval.current) window.clearInterval(flushInterval.current)
      if (workerPoolRef.current) workerPoolRef.current.terminate()
      const startup = startupTaskRef.current
      const heldLock = restoreLockReleaseRef.current
      void (async () => {
        if (startup) await startup.catch(() => console.error('Restore startup cleanup failed'))
        await Promise.allSettled([...inFlightTasksRef.current])
        let timeout: number | undefined
        try {
          await Promise.race([
            commitSessionUsageRef.current(),
            new Promise<never>((_, reject) => {
              timeout = window.setTimeout(() => reject(new Error('Usage save is still pending.')), 10000)
            })
          ])
        } catch (error) {
          console.error('Could not save usage during cleanup')
        } finally {
          if (timeout !== undefined) window.clearTimeout(timeout)
          if (heldLock && restoreLockReleaseRef.current === heldLock) releaseRestoreLock()
        }
      })()
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  useEffect(() => {
    if (logContainerRef.current) {
      const container = logContainerRef.current;
      const rAFId = requestAnimationFrame(() => {
        container.scrollTop = container.scrollHeight;
      });
      return () => cancelAnimationFrame(rAFId);
    }
  }, [logs])

  // Recover usage stored in IndexedDB when a previous submission could not finish.
  const flushUnstoredJournal = () => {
    if (journalFlushRef.current) return journalFlushRef.current
    const task = flushUnstoredUsage(unstoredUsageRef.current, entry => indexedDbService.set('telemetry', entry.key, entry.value))
    journalFlushRef.current = task
    void task.then(() => { journalFlushRef.current = null }, () => { journalFlushRef.current = null })
    return task
  }

  const recoverPendingUsage = async () => {
    if (!user) return
    if (usageRecoveryRunningRef.current) {
      usageRecoveryRequestedRef.current = true
      return
    }
    usageRecoveryRunningRef.current = true
    try {
      const storedKeys = new Set(await indexedDbService.getAllKeys('telemetry'))
      const keys = pendingUsageKeys(user.uid, [...storedKeys])
        .filter(key => storedKeys.has(key) && !syncingUsageKeysRef.current.has(key))
      if (!keys.length) return
      await withRestoreLock(Boolean(restoreLockReleaseRef.current), () => acquireRestoreLock(navigator.locks), async () => {
        let recovered = false
        await recoverAccountBatches(user.uid, keys, () => currentUserUidRef.current === user.uid && !disposedRef.current,
          key => indexedDbService.get('telemetry', key),
          batch => applyUsageBatch(db, user.uid, batch.batchId, batch.bytes, batch.files),
          async key => { await indexedDbService.remove('telemetry', key); recovered = true })
        if (recovered) await refreshUserData().catch(() => console.warn('Could not refresh account data after usage recovery'))
      })
    } catch {
      console.error("Failed to recover pending usage")
    } finally {
      usageRecoveryRunningRef.current = false
      if (usageRecoveryRequestedRef.current && !disposedRef.current) {
        usageRecoveryRequestedRef.current = false
        window.setTimeout(() => retryPendingUsageRef.current?.(), 0)
      }
    }
  }
  retryPendingUsageRef.current = () => {
    if (disposedRef.current) return
    void checkpointsRef.current.settle().then(() => flushUnstoredJournal()).then(() => {
      if (user && currentUserUidRef.current === user.uid && navigator.onLine && !disposedRef.current) void recoverPendingUsage()
    }).catch(() => console.warn('Could not save pending usage on this device'))
  }

  useEffect(() => {
    retryPendingUsageRef.current?.()
    const retryWhenOnline = () => retryPendingUsageRef.current?.()
    window.addEventListener('online', retryWhenOnline)
    return () => window.removeEventListener('online', retryWhenOnline)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [user])

  useEffect(() => {
    const timer = setInterval(() => {
      if (isProcessingRef.current) {
        setTimeTick(t => t + 1);
      }
    }, 1000);
    return () => clearInterval(timer);
  }, []);

  useEffect(() => {
    const timer = window.setInterval(() => {
      if (isProcessingRef.current) checkpointUsageRef.current()
    }, 10000)
    return () => window.clearInterval(timer)
  }, [])

  const updateActiveSession = async (status: 'initializing' | 'processing' | 'completed' | 'failed' | 'cancelled', fields: Record<string, unknown> = {}) => {
    if (!user || currentUserUidRef.current !== user.uid) return
    if (!sessionIdRef.current) {
      sessionIdRef.current = `${user.uid}_${Date.now()}`
    }

    const now = Date.now()
    const sessionRef = doc(db, 'active_sessions', sessionIdRef.current)
    const sessionId = sessionIdRef.current
    const historyId = historySessionIdRef.current
    const generation = pipelineGenerationRef.current
    const historyFields = {
      filesProcessed: statsBuffer.current.scanned,
      matched: statsBuffer.current.matched,
      recovered: statsBuffer.current.matched,
      failed: statsBuffer.current.errors,
      bytesProcessed: totalSessionBytesRef.current,
      duration: Date.now() - startTimeRef.current,
      status
    }

    try {
      await setDoc(sessionRef, {
        uid: user.uid,
        status,
        lastUpdated: now,
        ...fields
      }, { merge: true })

      // Dynamically update the user's dashboard recovery history record in Firestore
      if ((status === 'initializing' || status === 'processing') &&
        historyId && sessionIdRef.current === sessionId && pipelineGenerationRef.current === generation && currentUserUidRef.current === user.uid) {
        const historyRef = doc(db, 'recoveryHistory', user.uid, 'sessions', historyId)
        await setDoc(historyRef, historyFields, { merge: true }).catch(() => console.error("Failed to update dynamic recovery history"))
      }
    } catch {
      console.warn("Failed to update active session telemetry")
    }
  }

  const saveFinalHistory = async (uid: string, status: 'completed' | 'failed' | 'cancelled') => {
    const historyId = historySessionIdRef.current
    const { scanned, matched, errors } = statsBuffer.current
    if (currentUserUidRef.current !== uid || (!historyId && scanned === 0)) return

    const history = collection(db, 'recoveryHistory', uid, 'sessions')
    const summary = {
      filesProcessed: scanned,
      matched,
      recovered: matched,
      failed: errors,
      bytesProcessed: totalSessionBytesRef.current,
      duration: Date.now() - startTimeRef.current,
      status
    }
    if (historyId) {
      await setDoc(doc(history, historyId), summary, { merge: true })
    } else {
      await addDoc(history, { archiveName: 'Google Takeout export', timestamp: Date.now(), ...summary })
    }
  }

  useEffect(() => {
    checkpointUsageRef.current = () => {
      const ownerUid = usageOwnerUidRef.current
      if (!ownerUid) return
      const sessionId = sessionIdRef.current
      const batchId = crypto.randomUUID()
      const pending = pendingZipUsageRef.current.snapshot()
      checkpointsRef.current.capture({
        bytes: sessionBytesRef.current - pending.bytes,
        files: sessionFilesRef.current - pending.files,
      }, async ({ bytes, files }) => {
        const key = pendingUsageKey(ownerUid, `${sessionId || 'unknown'}:${batchId}`)
        const value = { uid: ownerUid, batchId, bytes, files }
        try {
          await indexedDbService.set('telemetry', key, value)
        } catch (error) {
          console.error('Could not checkpoint usage')
          unstoredUsageRef.current.push({ key, value })
          useToastStore.getState().addToast('Usage could not be saved on this device. It may be lost if you close this page.', 'error', 10000)
          if (!disposedRef.current) window.setTimeout(() => retryPendingUsageRef.current?.(), 0)
        }
      })
    }
  }, [])

  async function commitSessionUsage() {
    await checkpointsRef.current.settle()
    const pending = pendingZipUsageRef.current.snapshot()
    const { bytes: bytesToSave, files: filesToSave } = checkpointsRef.current.consume({
      bytes: sessionBytesRef.current - pending.bytes,
      files: sessionFilesRef.current - pending.files,
    })
    const sessionId = sessionIdRef.current
    const historyId = historySessionIdRef.current
    const ownerUid = usageOwnerUidRef.current
    const batchId = ownerUid ? crypto.randomUUID() : ''
    const pendingKey = ownerUid ? pendingUsageKey(ownerUid, `${sessionId || 'unknown'}:${batchId}`) : ''

    // Zero out trackers immediately to prevent duplicate updates
    sessionBytesRef.current = pending.bytes
    sessionFilesRef.current = pending.files
    setSessionBytes(pending.bytes)
    setSessionFiles(pending.files)
    if (bytesToSave <= 0 && filesToSave <= 0) return
    if (!ownerUid) {
      // Guest usage is already recorded when each file completes.
      return
    }

    const record = { uid: ownerUid, batchId, bytes: bytesToSave, files: filesToSave }
    try {
      await indexedDbService.set('telemetry', pendingKey, record)
    } catch {
      console.error("Failed to journal usage")
      unstoredUsageRef.current.push({ key: pendingKey, value: record })
      useToastStore.getState().addToast('Usage could not be saved on this device. It may be lost if you close this page.', 'error', 10000)
      if (!disposedRef.current) window.setTimeout(() => retryPendingUsageRef.current?.(), 0)
      return
    }
    if (currentUserUidRef.current !== ownerUid || !navigator.onLine) return

    const generation = pipelineGenerationRef.current
    syncingUsageKeysRef.current.add(pendingKey)
    void (async () => {
      await applyUsageBatch(db, ownerUid, batchId, bytesToSave, filesToSave)
      await indexedDbService.remove('telemetry', pendingKey).catch(() => console.warn('Usage saved, but its local record could not be removed'))
      if (disposedRef.current || currentUserUidRef.current !== ownerUid) return
      await refreshUserData().catch(() => console.warn('Usage was saved, but account data could not be refreshed'))

      // Dynamically update user's live session history record in Firestore
      if (historyId && isProcessingRef.current && sessionIdRef.current === sessionId &&
        pipelineGenerationRef.current === generation && currentUserUidRef.current === ownerUid) {
        const historyRef = doc(db, 'recoveryHistory', ownerUid, 'sessions', historyId)
        await setDoc(historyRef, {
          filesProcessed: statsBuffer.current.scanned,
          matched: statsBuffer.current.matched,
          recovered: statsBuffer.current.matched,
          failed: statsBuffer.current.errors,
          bytesProcessed: totalSessionBytesRef.current,
          duration: Date.now() - startTimeRef.current
        }, { merge: true }).catch(() => console.error("Failed to update dynamic recovery history"))
      }
    })().catch(() => console.warn("Account usage sync is pending"))
      .finally(() => syncingUsageKeysRef.current.delete(pendingKey))
  }

  const getOrCreateDir = async (root: FileSystemDirectoryHandle, parts: string[]): Promise<FileSystemDirectoryHandle> => {
    let current = root
    for (const part of parts) {
      const safe = sanitizeFilename(part)
      if (!safe) continue
      current = await current.getDirectoryHandle(safe, { create: true })
    }
    return current
  }

  // Re-grant folder access and resume session
  const handleReGrantPermissions = async () => {
    try {
      const session = pendingSession;
      if (!session) return;
      if (!canManageSession(session, currentUserUidRef.current)) {
        useToastStore.getState().addToast("Sign in to the account that started this restore to continue.", "error");
        return;
      }
      if (!hasCompleteSessionScan(session)) {
        useToastStore.getState().addToast(
          "The file scan did not finish. Discard this saved session and start again to include all files.",
          "error",
          10000
        );
        return;
      }
      if (session.outputMode !== 'folder') {
        useToastStore.getState().addToast(
          "This interrupted session cannot be resumed safely. Start a new restore and check any previously downloaded files.",
          "error",
          8000
        );
        return;
      }

      if (session.zipFile) {
        try {
          // Verify if File reference in IndexedDB is still readable
          await session.zipFile.slice(0, 10).arrayBuffer();
        } catch {
          useToastStore.getState().addToast(
            "The original ZIP is no longer accessible. Discard this saved session and start again with the original ZIP.",
            "error",
            10000
          );
          return;
        }
      } else if (session.takeoutHandle) {
        const status = await session.takeoutHandle.requestPermission({ mode: 'read' });
        if (status !== 'granted') {
          useToastStore.getState().addToast("Permission to read the source folder is required to resume.", "error");
          return;
        }
      }

      if (session.outputHandle) {
        const status = await session.outputHandle.requestPermission({ mode: 'readwrite' });
        if (status !== 'granted') {
          useToastStore.getState().addToast("Permission to write to the output folder is required to resume.", "error");
          return;
        }
      }

      proceedResume(session);
    } catch (err) {
      const errMsg = err instanceof Error ? err.message : String(err);
      console.error("Resumption re-grant failed");
      useToastStore.getState().addToast("Resumption failed: " + errMsg, "error");
    }
  };

  const proceedResume = async (session: ActiveSession) => {
    if (!canManageSession(session, currentUserUidRef.current)) return;
    if (startupTaskRef.current || isProcessingRef.current || isProcessing) return;
    const task = (async () => {
      let acquired = false;
      try {
        await lockRestore();
        acquired = true;
        const active = await sessionManagerRef.current.getActiveSession();
        if (disposedRef.current || !active || active.id !== session.id || !canManageSession(active, currentUserUidRef.current) || !hasCompleteSessionScan(active)) {
          throw new Error('The saved restore has changed. Refresh this page and check its status.');
        }
        if (!currentUserUidRef.current) await ensureGuestUsageLoaded();
        if (disposedRef.current || !canManageSession(active, currentUserUidRef.current)) return;
        await resumeSession(active);
      } catch (error) {
        const message = error instanceof Error ? error.message : String(error);
        useToastStore.getState().addToast(message, 'error', 10000);
      } finally {
        if (acquired && !pipelineLaunchedRef.current && !cancellingRef.current) releaseRestoreLock();
      }
    })();
    startupTaskRef.current = task;
    try { await task; } finally { if (startupTaskRef.current === task) startupTaskRef.current = null; }
  };

  const discardPendingSession = async () => {
    if (!pendingSession || !canManageSession(pendingSession, currentUserUidRef.current)) return;
    if (startupTaskRef.current || isProcessingRef.current || restoreLockReleaseRef.current) return;
    const task = (async () => {
      let acquired = false;
      try {
        await lockRestore();
        acquired = true;
        const active = await sessionManagerRef.current.getActiveSession();
        if (disposedRef.current || !active || active.id !== pendingSession.id || !canManageSession(active, currentUserUidRef.current)) {
          throw new Error('The saved restore has changed. Refresh this page and check its status.');
        }
        await sessionManagerRef.current.terminateSession('cancelled');
        setPendingSession(null);
      } catch (error) {
        console.error("Could not discard interrupted restore");
        useToastStore.getState().addToast(error instanceof Error ? error.message : "Could not discard the saved restore.", "error");
      } finally {
        if (acquired) releaseRestoreLock();
      }
    })();
    startupTaskRef.current = task;
    try { await task; } finally { if (startupTaskRef.current === task) startupTaskRef.current = null; }
  };

  const resumeSession = async (session: ActiveSession) => {
    if (currentUserUidRef.current !== (user?.uid || null)) {
      throw new Error('The signed-in account changed. Check your account and try again.');
    }
    resetReports(session.scannedCount > 0);
    usageOwnerUidRef.current = user?.uid || null;
    cancelForAccountChangeRef.current = () => cancelProcessing('account-change');
    sessionIdRef.current = session.id;
    historySessionIdRef.current = null;
    sessionManagerRef.current.setCurrentSession(session);
    currentSessionRef.current = session;
    setPendingSession(null);
    setTakeoutFolder(session.takeoutHandle);
    setZipFile(session.zipFile);
    setOutputFolder(session.outputHandle);

    setIsProcessing(true);
    isProcessingRef.current = true;
    setIsPaused(false);
    isPausedRef.current = false;

    statsBuffer.current = {
      scanned: session.scannedCount,
      matched: session.matchedCount,
      unmatched: session.unmatchedCount,
      exifFailed: 0,
      errors: session.errorCount,
      total: session.totalFiles
    };

    totalBytesRef.current = Number.isSafeInteger(session.totalSourceBytes) && (session.totalSourceBytes ?? -1) >= 0 ? session.totalSourceBytes! : 0;
    totalSessionBytesRef.current = Number.isSafeInteger(session.bytesProcessed) && session.bytesProcessed >= 0 ? session.bytesProcessed : 0;

    setStats({ ...statsBuffer.current });
    setProgress(Math.floor((session.scannedCount / session.totalFiles) * 100));
    setRestoreStatus("Resuming restoration...");
    setLogs([]);
    logsBuffer.current = [{ level: 'info', msg: `Resuming restoration... Re-checking in-flight files.` }];

    try {
      await indexedDbService.resetProcessingToPending();
    } catch {
      console.error("Failed to reset in-flight files status");
      setPendingSession(session);
      setRestoreStatus("Could not resume saved restore");
      setIsProcessing(false);
      isProcessingRef.current = false;
      useToastStore.getState().addToast("Could not prepare the saved files. Check browser storage and try again.", "error", 10000);
      return;
    }
    if (!isProcessingRef.current) return;

    startTimeRef.current = Date.now() - (session.lastUpdatedAt - session.startedAt);

    flushInterval.current = window.setInterval(() => {
      if (document.hidden) return;
      requestAnimationFrame(() => {
        setStats({ ...statsBuffer.current });
        setProgress(progressBuffer.current);
        if (startTimeRef.current && isProcessingRef.current && !isPausedRef.current) {
          const el = Math.max(1, Math.floor((Date.now() - startTimeRef.current) / 1000));
          setElapsedSeconds(el);
          setSpeedMBs(((totalSessionBytesRef.current / 1048576) / el).toFixed(2));
        }
        setSessionBytes(sessionBytesRef.current);
        setSessionFiles(sessionFilesRef.current);
        flushLogs();
      });
    }, 250);

    try {
      await processRestorePipeline(session, sessionManagerRef.current);
    } catch (err: any) {
      console.error("Resumption pipeline execution error");
      setRestoreStatus("Saved restore could not resume");
      logsBuffer.current.push({ level: 'error', msg: `Resumption Error: ${err.message}` });
      flushLogs();
      setIsProcessing(false);
      isProcessingRef.current = false;
      if (flushInterval.current) window.clearInterval(flushInterval.current);
      workerPoolRef.current?.terminate();
      workerPoolRef.current = null;
      await Promise.allSettled([...inFlightTasksRef.current]);
      if (!cancellingRef.current) releaseRestoreLock();
    }
  };

  const processRestorePipeline = async (session: ActiveSession, sessionManager: SessionManager) => {
    pipelineLaunchedRef.current = true;
    const generation = ++pipelineGenerationRef.current;
    const isCurrentRun = () => pipelineGenerationRef.current === generation && isProcessingRef.current;
    let zipTools: Promise<typeof import("@zip.js/zip.js")> | undefined;
    const loadZipTools = () => zipTools ??= import("@zip.js/zip.js");
    const zipSourceTools = session.zipFile ? await loadZipTools() : null;
    if (!isCurrentRun()) return;

    currentSessionRef.current = session;
    // 1. Initialize WorkerPool with selected engine
    const engine = useSettingsStore.getState().exifEngine;
    console.log('[PIPELINE ENGINE SELECTED]', engine);
    const driveProfile = useSettingsStore.getState().driveProfile;
    const effectiveWorkers = driveProfile === 'hdd' || session.zipFile || zipModeRef.current ? 1 : maxWorkersRef.current;
    console.log('[PIPELINE ENGINE: WASM ExifTool] Concurrency:', effectiveWorkers, 'Profile:', driveProfile);
    const pool = new WorkerPool(effectiveWorkers);
    workerPoolRef.current = pool;

    // 2. Open ZIP Reader if ZIP source
    let zipReader: ZipSourceReader<File> | null = null;
    let zipEntries: any[] = [];
    const zipEntryMap = new Map<string, any>();

    if (session.zipFile && zipSourceTools) {
      const { ZipReader, BlobReader } = zipSourceTools;
      zipReader = new ZipReader(new BlobReader(session.zipFile), { checkSignature: true });
      zipEntries = await zipReader.getEntries();
      if (!isCurrentRun()) {
        await zipReader.close();
        return;
      }

      for (const entry of zipEntries) {
        // Normalize Windows backslashes and apply NFC so lookups are consistent
        const normalizedFilename = normalizeZipPath(entry.filename).normalize('NFC');
        zipEntryMap.set(normalizedFilename, entry);
      }
    }

    // 3. Directory cache for local file handle listings (resolving JSON sidecars on-demand)
    // Cap at 500 entries to prevent unbounded growth on archives with many subdirectories.
    const DIR_CACHE_MAX = 500;
    const dirCache = new Map<string, Set<string>>();
    const getDirNames = async (dirHandle: FileSystemDirectoryHandle, pathKey: string): Promise<Set<string>> => {
      let cached = dirCache.get(pathKey);
      if (!cached) {
        // Evict oldest entries if we've hit the cap (simple FIFO eviction)
        if (dirCache.size >= DIR_CACHE_MAX) {
          const firstKey = dirCache.keys().next().value;
          if (firstKey !== undefined) dirCache.delete(firstKey);
        }
        cached = new Set<string>();
        // @ts-ignore
        for await (const [name] of dirHandle) {
          cached.add(name);
        }
        dirCache.set(pathKey, cached);
      }
      return cached;
    };

    const albumNames = new Map<string, Promise<string>>();
    const isUserAlbum = (name: string) => {
      const trimmed = name.trim();
      return !!trimmed && !/^Photos from \d{4}$/i.test(trimmed)
        && !['bin', 'archive', 'trash', 'locked folder', 'similar shots'].includes(trimmed.toLowerCase());
    };
    const getAlbumName = async (directory: string, folderName: string, readMetadata: () => Promise<string | undefined>) => {
      if (!isUserAlbum(folderName)) return undefined;
      let pending = albumNames.get(directory);
      if (!pending) {
        if (albumNames.size >= DIR_CACHE_MAX) {
          const oldest = albumNames.keys().next().value;
          if (oldest !== undefined) albumNames.delete(oldest);
        }
        pending = readMetadata().then(raw => {
          const title = raw === undefined ? undefined : safeParseJson(raw)?.title;
          return typeof title === 'string' && isUserAlbum(title) ? title.trim() : folderName;
        });
        albumNames.set(directory, pending);
      }
      try {
        return await pending;
      } catch {
        if (albumNames.get(directory) === pending) albumNames.delete(directory);
        return folderName;
      }
    };

    // 4. Retry in-flight files without deleting existing output.
    await sessionManager.revertInFlightFiles();

    // 5. Get total pending count
    const totalPending = await sessionManager.getPendingCount();
    statsBuffer.current.total = (session.scannedCount || 0) + totalPending;

    // 6. Queue-based concurrency engine (prevents premature break / worker starvation freeze)
    const inflightLimit = (session.zipFile || zipModeRef.current) ? 1 : effectiveWorkers;
    const memoryBudget = restoreMemoryBudget((navigator as Navigator & { deviceMemory?: number }).deviceMemory);
    const timestampCatalog: TimestampCatalogEntry[] | null =
      !zipModeRef.current && useSettingsStore.getState().generateSyncScript ? [] : null;
    let inFlightCount = 0;
    let inFlightBytes = 0;
    const fileQueue: FileRecord[] = [];
    let isFetchingPage = false;
    let noMorePending = false;
    let lastPendingId: string | null = null;
    let outputReservation: Promise<void> = Promise.resolve();
    const usedZipPaths = new Set<string>();
    let guestReservedFiles = 0;
    let guestQuotaWaiters: Array<() => void> = [];
    let finishing = false;

    const failQueue = () => {
      if (!isCurrentRun()) return;
      console.error("Restore queue failed");
      pipelineGenerationRef.current++;
      isProcessingRef.current = false;
      if (flushInterval.current) window.clearInterval(flushInterval.current);
      flushInterval.current = null;
      workerPoolRef.current?.terminate();
      workerPoolRef.current = null;
      const message = zipModeRef.current
        ? "Restore stopped because local session data could not be read or updated. The current ZIP part may not have downloaded. Keep your originals and check your downloads before retrying."
        : "Restore stopped because local session data could not be read or updated. Keep your originals and check any partial output before retrying.";
      setRestoreStatus("Restore stopped");
      flushLogs([{ level: 'error', msg: message }]);
      useToastStore.getState().addToast(message, "error", 10000);
      queueMicrotask(() => {
        void finishZipFailure(zipReader);
      });
    };

    const pumpQueue = async () => {
      if (!isCurrentRun() || isPausedRef.current) {
        if (inFlightCount === 0 && !isCurrentRun()) {
          if (zipReader) {
            try { await zipReader.close(); } catch {}
          }
          if (pipelineGenerationRef.current === generation) resumeNextRef.current = null;
        }
        return;
      }

      // If queue is running low, fetch next slice of pending files
      if (fileQueue.length < inflightLimit * 3 && !isFetchingPage && !noMorePending) {
        isFetchingPage = true;
        try {
          const nextBatch = await sessionManager.getPendingFilesPage(lastPendingId, 150);
          if (!isCurrentRun()) return;
          if (!nextBatch || nextBatch.length === 0) {
            noMorePending = true;
          } else {
            lastPendingId = nextBatch[nextBatch.length - 1].id;
            fileQueue.push(...nextBatch);
            if (nextBatch.length < 150) {
              noMorePending = true;
            }
          }
        } catch (err) {
          console.error("Failed to load pending files batch");
          throw err;
        } finally {
          isFetchingPage = false;
        }
      }

      // Check if completely drained and trigger auto-completion
      if (inFlightCount === 0 && fileQueue.length === 0) {
        const remainingInDb = await sessionManager.getPendingCount();
        if (!isCurrentRun()) return;
        if (remainingInDb === 0 && isProcessingRef.current && !finishing) {
          finishing = true;
          if (zipReader) {
            try { await zipReader.close(); } catch {}
          }
          if (!isCurrentRun()) return;
          resumeNextRef.current = null;
          if (zipModeRef.current) {
            if (!await downloadCurrentZipChunk()) return;
          }
          if (isCurrentRun()) await completeProcessing(timestampCatalog);
          return;
        } else if (remainingInDb > 0 && isProcessingRef.current && !isPausedRef.current) {
          noMorePending = false;
          lastPendingId = null;
        }
      }

      // Dispatch up to inflightLimit tasks
      while (inFlightCount < inflightLimit && fileQueue.length > 0) {
        if (!isCurrentRun() || isPausedRef.current) break;
        if (inFlightBytes >= memoryBudget.activeBytes) break;

        const nextFile = fileQueue[0];
        if (!nextFile) {
          fileQueue.shift();
          continue;
        }

        const reservedBytes = restoreFileReservation(nextFile.bytes, memoryBudget.activeBytes);
        if (inFlightBytes + reservedBytes > memoryBudget.activeBytes) break;

        fileQueue.shift();
        inFlightCount++;
        inFlightBytes += reservedBytes;
        setActiveWorkersCount(inFlightCount);

        // Execute task in self-contained worker closure
        const task = (async (fileRecord: FileRecord) => {
          let writable: any = null;
          let guestReservation = 0;
          let outputDescription = '';
          try {
            // Check quota limits
            if (!user && getGuestUsage().files >= GUEST_MAX_FILES) {
              pipelineGenerationRef.current++;
              isProcessingRef.current = false;
              queueMicrotask(() => { void haltDueToQuota(); });
              return;
            }

            await sessionManager.claimFile(fileRecord.id);

            let size = fileRecord.bytes;
            let fileObj: File | null = null;
            let zipEntry: any = null;

            let parentDirHandle = fileRecord.dirHandle;
            let fileHandle = fileRecord.fileHandle;

            if (session.takeoutHandle && fileRecord.relativePath) {
              try {
                let current = session.takeoutHandle;
                for (const part of fileRecord.relativePath) {
                  current = await current.getDirectoryHandle(part);
                }
                parentDirHandle = current;
                fileHandle = await current.getFileHandle(fileRecord.filename);
              } catch {
                console.warn("Could not reopen a file from the Takeout folder.");
              }
            }

            if (fileHandle) {
              try {
                fileObj = await fileHandle.getFile();
              } catch {
                if (parentDirHandle) {
                  const freshHandle = await parentDirHandle.getFileHandle(fileRecord.filename);
                  fileObj = await freshHandle.getFile();
                } else {
                  throw new Error("Parent directory handle not found.");
                }
              }
              size = fileObj.size;
            } else if (fileRecord.zipPath && zipReader) {
              zipEntry = zipEntryMap.get(normalizeZipPath(fileRecord.zipPath).normalize('NFC'));
              if (zipEntry) {
                size = zipEntry.uncompressedSize;
              }
            }

            if (!fileObj && !zipEntry) {
              throw new Error("Source file reference not found.");
            }
            if (!Number.isSafeInteger(size) || size < 0) throw new Error("The source file has an invalid size.");
            if (!isCurrentRun()) return;
            const zipCompressionLevel = /\.(?:jpe?g|png|webp|gif|heic|heif|avif|mp4|m4v|mov|webm|mkv)$/i.test(fileRecord.filename) ? 0 : undefined;
            if (zipModeRef.current) {
              if (size > memoryBudget.zipPartBytes || (zipEntry && size > memoryBudget.fileBytes)) {
                throw new Error("This file is too large for a browser ZIP download on this device. Restore to a folder or use the desktop app.");
              }
              if (currentZipWriterRef.current && currentZipBytesRef.current + size > memoryBudget.zipPartBytes) {
                if (!await downloadCurrentZipChunk() || !isCurrentRun()) return;
              }
            }
            if (!user) {
              while (isCurrentRun()) {
                const decision = guestQuotaDecision(getGuestUsage().files + pendingGuestZipUsageRef.current.snapshot().files, guestReservedFiles);
                if (decision === 'fit') break;
                if (decision === 'limit') {
                  pipelineGenerationRef.current++;
                  isProcessingRef.current = false;
                  queueMicrotask(() => { void haltDueToQuota(); });
                  return;
                }
                await new Promise<void>(resolve => { guestQuotaWaiters.push(resolve); });
              }
              if (!isCurrentRun()) return;
              guestReservation = 1;
              guestReservedFiles++;
            }

            let epochSec: number | null = null;
            let lat: number | undefined = undefined;
            let lng: number | undefined = undefined;
            let description: string | undefined = undefined;
            let people: string[] | undefined = undefined;
            let albumName: string | undefined = undefined;

            if (fileHandle && parentDirHandle) {
              const pathKey = fileRecord.relativePath.join('/');
              const allNames = await getDirNames(parentDirHandle, pathKey);
              const jsonName = findMatchingJsonName(fileRecord.filename, allNames);
              if (jsonName) {
                try {
                  const jsonHandle = await parentDirHandle.getFileHandle(jsonName);
                  const jsonFile = await jsonHandle.getFile();
                  const metadata = jsonFile.size <= MAX_RESTORE_SIDECAR_BYTES ? parseMediaSidecar(await jsonFile.text()) : null;
                  if (metadata) {
                    ({ epochSec, description, people } = metadata);
                    lat = metadata.lat ?? undefined;
                    lng = metadata.lng ?? undefined;
                  }
                } catch {}
              }

              albumName = await getAlbumName(pathKey, parentDirHandle.name, async () => {
                try {
                  const metaHandle = await parentDirHandle.getFileHandle('metadata.json');
                  const metaFile = await metaHandle.getFile();
                  if (metaFile.size <= MAX_RESTORE_SIDECAR_BYTES) return await metaFile.text();
                } catch (error) {
                  if (!(error instanceof DOMException && error.name === 'NotFoundError')) throw error;
                }
              });
            } else if (fileRecord.zipPath) {
              epochSec = fileRecord.epochSec;
              if (fileRecord.lat != null && fileRecord.lng != null && (Math.abs(fileRecord.lat) > 0.0001 || Math.abs(fileRecord.lng) > 0.0001)) {
                lat = fileRecord.lat;
                lng = fileRecord.lng;
              }
              if (fileRecord.description && fileRecord.description.trim()) {
                description = fileRecord.description.trim();
              }
              people = fileRecord.people;

              const normalizedPath = normalizeZipPath(fileRecord.zipPath);
              const parts = normalizedPath.split('/');
              parts.pop();
              const dirPath = parts.join('/');
              const folderName = parts[parts.length - 1] || '';
              albumName = await getAlbumName(dirPath, folderName, async () => {
                const metaZipPath = `${dirPath}/metadata.json`.normalize('NFC');
                const metaEntry = zipEntryMap.get(metaZipPath);
                if (metaEntry?.getData && metaEntry.uncompressedSize <= MAX_RESTORE_SIDECAR_BYTES) {
                  const { TextWriter } = await loadZipTools();
                  return metaEntry.getData(new TextWriter());
                }
              });
            }

            let bufferOrBlob: any = null;
            let actionStr = 'Copied (no usable date; metadata not restored)';
            let levelStr = 'warn';

            const organizeByYearMonth = useSettingsStore.getState().organizeYearMonth;
            const outputPath = (restored: boolean): string[] => {
              if (restored && organizeByYearMonth && epochSec) {
                const dt = new Date(epochSec * 1000);
                const y = String(dt.getFullYear());
                return ['restored', y, `${y}-${String(dt.getMonth() + 1).padStart(2, '0')}`];
              }
              return [restored ? 'restored' : 'unmatched', ...fileRecord.relativePath];
            };
            const outputHandle = async (path: string[]) => {
              const previous = outputReservation;
              let release!: () => void;
              outputReservation = new Promise<void>(resolve => { release = resolve; });
              await previous;
              try {
                const perm = await (session.outputHandle as any).queryPermission?.({ mode: 'readwrite' });
                if (perm === 'denied') throw new Error('Write permission was denied. Select the output folder again.');
                if (perm === 'prompt') {
                  const granted = await (session.outputHandle as any).requestPermission?.({ mode: 'readwrite' });
                  if (granted !== 'granted') throw new Error('Write permission is required. Select the output folder again.');
                }
                const dir = await getOrCreateDir(session.outputHandle!, path);
                return await getUniqueFileHandle(dir, fileRecord.filename);
              } catch (error: unknown) {
                const detail = error instanceof Error ? error.message : String(error);
                throw new Error(`Could not create the output file: ${detail}`);
              } finally {
                release();
              }
            };

            const isVideo = isVideoFilename(fileRecord.filename);
            const isSupported = isSupportedImageFormat(fileRecord.filename) || isVideo;

            const hasMetadataToWrite = isSupported && (epochSec || (!isVideo && lat !== undefined && lng !== undefined));
            const canBufferForMetadata = size <= memoryBudget.fileBytes && size <= reservedBytes;
            if (hasMetadataToWrite && canBufferForMetadata) {
              actionStr = isVideo ? 'Restored (Video Meta)' : 'Restored';
              levelStr = 'success';

              if (fileObj) {
                bufferOrBlob = await fileObj.arrayBuffer();
              } else if (zipEntry) {
                const { Uint8ArrayWriter } = await loadZipTools();
                const bytes = await zipEntry.getData!(new Uint8ArrayWriter());
                bufferOrBlob = bytes.buffer;
              }

              if (!isCurrentRun()) return;
              if (bufferOrBlob) {
                const taskName = isVideo ? 'inject_video' : 'inject_wasm';
                const res = await pool.runTask(taskName, {
                  buffer: bufferOrBlob,
                  epochSec,
                  lat,
                  lng,
                  filename: fileRecord.filename,
                  description,
                  people,
                  albumName,
                  type: isVideo ? 'video' : 'image'
                }, [bufferOrBlob]);

                if (!isCurrentRun()) return;
                if (!(res?.buffer instanceof ArrayBuffer) || (size > 0 && res.buffer.byteLength === 0) || typeof res.success !== 'boolean') {
                  throw new Error('Metadata worker returned an invalid file. No output was saved.');
                }
                bufferOrBlob = res.buffer;
                if (res.success) {
                  actionStr = epochSec ? 'Restored' : 'Location restored; date unavailable';
                  if (!epochSec) levelStr = 'warn';
                } else {
                  actionStr = `Copied (Meta fallback: ${res.error || 'skipped'})`;
                  levelStr = 'warn';
                  statsBuffer.current.exifFailed += 1;
                }
              }

              if (!bufferOrBlob) {
                throw new Error("Failed to read file contents.");
              }

              const outRelativePath = outputPath(levelStr === 'success');
              if (zipModeRef.current) {
                const { BlobReader, BlobWriter, ZipWriter } = await loadZipTools();
                if (!isCurrentRun()) return;
                if (!currentZipWriterRef.current) {
                  const blobWriter = new BlobWriter("application/zip");
                  currentZipBlobWriterRef.current = blobWriter;
                  currentZipWriterRef.current = new ZipWriter(blobWriter);
                }
                const zipEntryPath = reserveZipPath([...outRelativePath, fileRecord.filename].join('/'), usedZipPaths);
                const dateObj = epochSec ? new Date(epochSec * 1000)
                  : fileObj ? new Date(fileObj.lastModified) : zipEntry.lastModDate;
                await currentZipWriterRef.current.add(zipEntryPath, new BlobReader(new Blob([bufferOrBlob])), {
                  lastModDate: dateObj,
                  level: zipCompressionLevel,
                });
                outputDescription = `ZIP part ${currentZipPartRef.current} entry: ${zipEntryPath}`;
                currentZipBytesRef.current += size;
              } else {
                const outHandle = await outputHandle(outRelativePath);
                writable = await outHandle.createWritable();
                await writable.write(bufferOrBlob);
                await writable.close();
                writable = null;
                bufferOrBlob = null;
                const relPath = [...outRelativePath, outHandle.name].join('/');
                outputDescription = `Output: ${relPath}`;
                if (timestampCatalog && epochSec && levelStr === 'success') {
                  timestampCatalog.push({ path: relPath, epoch: epochSec });
                }
              }
            } else {
              if (!isCurrentRun()) return;
              if (hasMetadataToWrite) actionStr = 'Copied unchanged (too large to safely restore metadata in this run)';
              else if (epochSec) actionStr = 'Copied (unsupported metadata format)';
              const outRelativePath = outputPath(false);

              if (zipModeRef.current) {
                const { BlobReader, BlobWriter, ZipWriter, Uint8ArrayWriter } = await loadZipTools();
                if (!isCurrentRun()) return;
                if (!currentZipWriterRef.current) {
                  const blobWriter = new BlobWriter("application/zip");
                  currentZipBlobWriterRef.current = blobWriter;
                  currentZipWriterRef.current = new ZipWriter(blobWriter);
                }
                const zipEntryPath = reserveZipPath([...outRelativePath, fileRecord.filename].join('/'), usedZipPaths);
                const dateObj = epochSec ? new Date(epochSec * 1000)
                  : fileObj ? new Date(fileObj.lastModified) : zipEntry.lastModDate;

                let contentReader: any;
                if (fileObj) {
                  contentReader = new BlobReader(fileObj);
                } else if (zipEntry) {
                  const writer = new Uint8ArrayWriter();
                  const bytes = await zipEntry.getData!(writer);
                  contentReader = new BlobReader(new Blob([bytes]));
                } else {
                  throw new Error("Failed to resolve file reference.");
                }

                if (!isCurrentRun()) return;
                await currentZipWriterRef.current.add(zipEntryPath, contentReader, {
                  lastModDate: dateObj,
                  level: zipCompressionLevel,
                });
                outputDescription = `ZIP part ${currentZipPartRef.current} entry: ${zipEntryPath}`;
                currentZipBytesRef.current += size;
              } else {
                const outHandle = await outputHandle(outRelativePath);
                writable = await outHandle.createWritable();
                if (fileObj) {
                  const readableStream = fileObj.stream();
                  await readableStream.pipeTo(writable);
                  writable = null;
                } else if (zipEntry) {
                  await zipEntry.getData!(writable, { preventClose: true });
                  await writable.close();
                  writable = null;
                } else {
                  throw new Error("Failed to resolve file reference for streaming.");
                }
                outputDescription = `Output: ${[...outRelativePath, outHandle.name].join('/')}`;
              }
            }

            let zipPartDownloaded = false;
            if (zipModeRef.current && currentZipBytesRef.current >= memoryBudget.zipPartBytes) {
              if (!await downloadCurrentZipChunk()) return;
              zipPartDownloaded = true;
            }

            try {
              await sessionManager.confirmFile(fileRecord.id, 'completed', size, epochSec, undefined, levelStr === 'success');
            } catch {
              failQueue();
              return;
            }

            bufferOrBlob = null;
            fileObj = null;
            zipEntry = null;

            if (levelStr === 'success') {
              statsBuffer.current.matched += 1;
            } else if (levelStr === 'warn' && actionStr.startsWith('Copied (Meta')) {
              // counted as exifFailed
            } else if (levelStr === 'warn') {
              statsBuffer.current.unmatched += 1;
            } else {
              statsBuffer.current.errors += 1;
            }
            statsBuffer.current.scanned += 1;

            sessionBytesRef.current += size;
            sessionFilesRef.current += 1;
            if (user && zipModeRef.current && !zipPartDownloaded) {
              pendingZipUsageRef.current.add(size);
            }
            totalSessionBytesRef.current += size;
            if (!user) {
              guestReservedFiles -= guestReservation;
              guestReservation = 0;
              if (zipModeRef.current && !zipPartDownloaded) pendingGuestZipUsageRef.current.add(size);
              else recordGuestUsage(1, size);
            }

            logsBuffer.current.push({
              level: levelStr,
              path: fileRecord.relativePath,
              filename: fileRecord.filename,
              action: actionStr,
              output: outputDescription
            });
            if (logsBuffer.current.length > 400) logsBuffer.current.shift();
            const logTs = new Date().toISOString().replace('T', ' ').substring(0, 19);
            const fullRel = fileRecord.relativePath.length > 0 ? '/' + fileRecord.relativePath.join('/') + '/' : '/';
            const logLine = fullRel + fileRecord.filename + ' | ' + actionStr + (outputDescription ? ' | ' + outputDescription : '');
            const reportLabel = levelStr === 'success' ? 'WRITE REPORTED SUCCESSFUL' : levelStr === 'warn' ? 'REVIEW' : 'ERROR';
            appendReportLine(`[${logTs}] ${reportLabel}: ${logLine}`, levelStr !== 'success');
            fileBuffer.current = fileRecord.filename;
            progressBuffer.current = statsBuffer.current.total > 0
              ? Math.floor((statsBuffer.current.scanned / statsBuffer.current.total) * 100)
              : 0;

          } catch (err: any) {
            if (writable) {
              try { await writable.abort(); } catch {}
            }
            console.error("A file could not be processed. See the local report for details.");

            const errorMessage = err instanceof Error ? err.message : String(err || 'Unknown error');
            await sessionManager.confirmFile(fileRecord.id, 'failed', fileRecord.bytes, null, errorMessage);

            statsBuffer.current.errors += 1;
            statsBuffer.current.scanned += 1;

            const errorAction = `Error: ${errorMessage}`;
            logsBuffer.current.push({
              level: 'error',
              path: fileRecord.relativePath,
              filename: fileRecord.filename,
              action: errorAction
            });
            if (logsBuffer.current.length > 400) logsBuffer.current.shift();
            const logTs = new Date().toISOString().replace('T', ' ').substring(0, 19);
            const fullRel = fileRecord.relativePath.length > 0 ? '/' + fileRecord.relativePath.join('/') + '/' : '/';
            const logLine = '[' + logTs + '] ERROR: ' + fullRel + fileRecord.filename + ' | ' + errorAction;
            appendReportLine(logLine, true);
            fileBuffer.current = fileRecord.filename;
            progressBuffer.current = statsBuffer.current.total > 0
              ? Math.floor((statsBuffer.current.scanned / statsBuffer.current.total) * 100)
              : 0;
          } finally {
            guestReservedFiles -= guestReservation;
            const waiters = guestQuotaWaiters;
            guestQuotaWaiters = [];
            waiters.forEach(resolve => resolve());
            inFlightCount--;
            inFlightBytes -= reservedBytes;
            setActiveWorkersCount(inFlightCount);

            // Yield slightly for garbage collection every 10 files
            if (statsBuffer.current.scanned % 10 === 0) {
              await new Promise(r => setTimeout(r, 5));
            }

            // Immediately trigger next queue items
            void pumpQueue().catch(failQueue);

            // Completion check: when all workers and queues are drained
            if (isCurrentRun() && inFlightCount === 0 && fileQueue.length === 0) {
              const remainingInDb = await sessionManager.getPendingCount();
              if (remainingInDb === 0 && isCurrentRun() && !finishing) {
                finishing = true;
                if (zipReader) {
                  try { await zipReader.close(); } catch {}
                }
                if (isCurrentRun()) {
                  resumeNextRef.current = null;
                  if (zipModeRef.current) {
                    if (!await downloadCurrentZipChunk()) return;
                  }
                  if (isCurrentRun()) await completeProcessing(timestampCatalog);
                }
              } else if (remainingInDb > 0 && isCurrentRun() && !isPausedRef.current) {
                noMorePending = false;
                lastPendingId = null;
                void pumpQueue().catch(failQueue);
              }
            }
          }
        })(nextFile);
        inFlightTasksRef.current.add(task);
        task.then(
          () => inFlightTasksRef.current.delete(task),
          () => { inFlightTasksRef.current.delete(task); failQueue(); }
        );
      }
    };

    resumeNextRef.current = () => { void pumpQueue().catch(failQueue); };

    // Trigger initial batch
    void pumpQueue().catch(failQueue);
  };

  const haltDueToQuota = async () => {
    try {
    if (workerPoolRef.current) {
      workerPoolRef.current.terminate()
      workerPoolRef.current = null
    }
    await Promise.allSettled([...inFlightTasksRef.current])
    const hasPartialZip = Boolean(currentZipWriterRef.current)
    if (hasPartialZip && !await downloadCurrentZipChunk()) return
    setActiveWorkersCount(0)

    if (flushInterval.current) {
      window.clearInterval(flushInterval.current)
      flushInterval.current = null
    }

    setUseDeepExif(false)
    useDeepExifRef.current = false
    setRestoreStatus("Restore stopped at the guest limit")

    const quotaErrMsg = `Quota Exceeded! Halted after processing ${statsBuffer.current.scanned} files.`
    logsBuffer.current.push({ level: 'error', msg: quotaErrMsg })
    flushLogs()

    const finalBytes = sessionBytesRef.current
    await sessionManagerRef.current.terminateSession('failed')
    await commitSessionUsage()
    void updateActiveSession('failed', {
      scanned: statsBuffer.current.scanned,
      bytesProcessed: finalBytes,
      currentFile: "Halted: Quota Exceeded"
    })

    if (user) {
      void saveFinalHistory(user.uid, 'failed').catch(() => console.warn('Failed to sync the restore history'))
    }

    if (!user) {
      setQuotaAlert({
        open: true,
        message: hasPartialZip
          ? "The next file would exceed the 100-file guest limit. A ZIP containing files processed so far was prepared for download; check that your browser saved it. Sign in for free, then start a new restore and keep your originals."
          : "The next file would exceed the 100-file guest limit. Sign in for free, then start a new restore and check any files already saved."
      });
      return;
    }

    setQuotaAlert({
      open: true,
      message: "Restoration stopped after reaching the guest limit. Start a new restore while signed in, and check any files already saved. A partially prepared ZIP may not have downloaded."
    })
    } catch (error) {
      const message = `Could not finish stopping the restore: ${error instanceof Error ? error.message : String(error)}`
      console.error("Could not finish stopping the restore. See the local report for details.")
      setLogs(prev => [...prev, { level: 'error', msg: message }])
      useToastStore.getState().addToast(message, "error", 10000)
    } finally {
      setStats({ ...statsBuffer.current })
      setIsProcessing(false)
      releaseRestoreLock()
    }
  }

  const downloadCurrentZipChunk = async () => {
    if (!currentZipWriterRef.current) return true
    const zipWriter = currentZipWriterRef.current
    currentZipWriterRef.current = null
    currentZipBlobWriterRef.current = null

    try {
      setRestoreStatus("Packaging ZIP archive...")
      const zipBlob = await zipWriter.close()
      const url = URL.createObjectURL(zipBlob)
      const a = document.createElement('a')
      a.href = url
      const takeoutName = zipFile?.name || takeoutFolder?.name || 'Takeout'
      a.download = `${takeoutName.replace(/\.[^/.]+$/, "")}_Restored_Part${currentZipPartRef.current}.zip`
      document.body.appendChild(a)
      try {
        a.click()
      } finally {
        a.remove()
        window.setTimeout(() => URL.revokeObjectURL(url), 1000)
      }

      currentZipPartRef.current += 1
      currentZipBytesRef.current = 0
      pendingZipUsageRef.current.take()
      const guestUsage = pendingGuestZipUsageRef.current.take()
      if (guestUsage.files || guestUsage.bytes) recordGuestUsage(guestUsage.files, guestUsage.bytes)
      return true
    } catch {
      console.error("Could not finish the ZIP download. See the local report for details.")
      pipelineGenerationRef.current++
      isProcessingRef.current = false
      if (flushInterval.current) window.clearInterval(flushInterval.current)
      flushInterval.current = null
      workerPoolRef.current?.terminate()
      workerPoolRef.current = null
      const message = "ZIP packaging failed. The current archive may not have downloaded. Keep your originals and check your downloads before starting again."
      setRestoreStatus("ZIP packaging failed")
      flushLogs([{ level: 'error', msg: message }])
      useToastStore.getState().addToast(message, "error", 10000)
      queueMicrotask(() => { void finishZipFailure() })
      return false
    }
  }

  const finishZipFailure = async (sourceReader: ZipSourceReader<File> | null = null) => {
    try {
      await Promise.allSettled([...inFlightTasksRef.current])
      currentZipWriterRef.current = null
      currentZipBlobWriterRef.current = null
      currentZipBytesRef.current = 0
      const pending = pendingZipUsageRef.current.take()
      pendingGuestZipUsageRef.current.take()
      sessionBytesRef.current -= pending.bytes
      sessionFilesRef.current -= pending.files
      await commitSessionUsage()
      if (sourceReader) await sourceReader.close().catch(() => console.warn("Could not close the source ZIP."))
      await sessionManagerRef.current.terminateSession('failed')
    } catch {
      console.error("Could not finish restore failure cleanup.")
      setLogs(prev => [...prev, { level: 'error', msg: 'Could not finish restore failure cleanup. Check the results before retrying.' }])
    } finally {
      setActiveWorkersCount(0)
      setStats({ ...statsBuffer.current })
      setIsProcessing(false)
      releaseRestoreLock()
    }
  }

  const completeProcessing = async (timestampCatalog: TimestampCatalogEntry[] | null) => {
    pipelineGenerationRef.current++
    isProcessingRef.current = false
    try {
    setUseDeepExif(false)
    useDeepExifRef.current = false
    setZipMode(false)
    zipModeRef.current = false
    currentZipWriterRef.current = null
    currentZipBlobWriterRef.current = null
    setActiveWorkersCount(0)

    if (flushInterval.current) {
      window.clearInterval(flushInterval.current)
      flushInterval.current = null
    }

    setStats({ ...statsBuffer.current })
    setProgress(100)
    setRestoreStatus("Finalizing results...")

    // Prepare reports for download and write copies for folder output.
    const outHandle = currentSessionRef.current?.outputMode === 'zip' ? null : currentSessionRef.current?.outputHandle || outputFolder;
    const { auditReport, issuesReport } = finalizeReports(statsBuffer.current);

    if (outHandle) {
      try {
        const aHandle = await getUniqueFileHandle(outHandle, "restoration_log.txt");
        const aWritable = await aHandle.createWritable();
        await aWritable.write(auditReport);
        await aWritable.close();

        const iHandle = await getUniqueFileHandle(outHandle, "restoration_issues.txt");
        const iWritable = await iHandle.createWritable();
        await iWritable.write(issuesReport);
        await iWritable.close();
      } catch {
        console.warn("Could not save the reports to the output folder.");
        const message = "One or more reports could not be saved to the output folder. Use Download Log and Issues Report to save them separately.";
        logsBuffer.current.push({ level: 'warn', msg: message });
        useToastStore.getState().addToast(message, "error", 10000);
      }
    }

    // Auto-generate sync scripts (.bat for Windows, .sh for Mac/Linux) in output folder if direct folder mode was used
    if (outHandle && timestampCatalog?.length) {
      try {
        for (const name of ['file_timestamps.json', 'sync_windows_dates.bat', 'sync_macos_linux.sh']) {
          try {
            await outHandle.getFileHandle(name);
            throw new Error(`${name} already exists; timestamp helper files were not generated.`);
          } catch (err) {
            if (!(err instanceof DOMException) || err.name !== 'NotFoundError') throw err;
          }
        }
        const jsonHandle = await outHandle.getFileHandle('file_timestamps.json', { create: true });
        const jsonWritable = await jsonHandle.createWritable();
        await jsonWritable.write(JSON.stringify(timestampCatalog, null, 2));
        await jsonWritable.close();

        // 1. Windows batch script
        const batHandle = await outHandle.getFileHandle('sync_windows_dates.bat', { create: true });
        const batWritable = await batHandle.createWritable();
        await batWritable.write(generateSyncBatContent());
        await batWritable.close();

        // 2. macOS & Linux shell script
        const shHandle = await outHandle.getFileHandle('sync_macos_linux.sh', { create: true });
        const shWritable = await shHandle.createWritable();
        await shWritable.write(generateSyncShContent());
        await shWritable.close();

        logsBuffer.current.push({
          level: 'success',
          filename: 'sync_windows_dates.bat / sync_macos_linux.sh',
          action: 'Generated in output folder — run to sync File Explorer / Finder Date Modified'
        });
      } catch (scriptErr) {
        console.warn("Could not write the timestamp helper files to the output folder.");
        logsBuffer.current.push({ level: 'warn', msg: `Timestamp helper files were not generated: ${scriptErr instanceof Error ? scriptErr.message : String(scriptErr)}` });
      }
    }

    flushLogs()

    const finalBytes = sessionBytesRef.current
    await sessionManagerRef.current.terminateSession('completed')
    await commitSessionUsage()
    void updateActiveSession('completed', {
      scanned: statsBuffer.current.scanned,
      matched: statsBuffer.current.matched,
      bytesProcessed: finalBytes,
      currentFile: 'Processing Complete'
    })

    if (user && currentUserUidRef.current === user.uid && statsBuffer.current.scanned > 0) {
      const duration = Date.now() - startTimeRef.current
      const recoveryWrite = addDoc(collection(db, 'recoveries'), {
        uid: user.uid,
        timestamp: Date.now(),
        scanned: statsBuffer.current.scanned,
        matched: statsBuffer.current.matched,
        unmatched: statsBuffer.current.unmatched,
        errors: statsBuffer.current.errors,
        bytesProcessed: totalSessionBytesRef.current,
        duration
      })

      void Promise.all([recoveryWrite, saveFinalHistory(user.uid, 'completed')]).catch(() => {
        console.warn("Failed to sync the completed restore summary")
        if (!disposedRef.current && currentUserUidRef.current === user.uid) {
          useToastStore.getState().addToast("Local processing finished, but some account history could not be saved.", "error", 10000)
        }
      })
    }

    if (user && statsBuffer.current.scanned === 0) {
      void saveFinalHistory(user.uid, 'completed').catch(() => console.warn('Failed to sync the restore history'))
    }

    if (userData && statsBuffer.current.scanned > 0) {
      const globalRef = doc(db, 'platform_stats', 'global')
      setDoc(globalRef, {
        filesRestored: increment(statsBuffer.current.matched),
        filesScanned: increment(statsBuffer.current.scanned),
        bytesProcessed: increment(finalBytes),
        ticketsResolved: increment(0)
      }, { merge: true }).catch(() => console.error("Could not update aggregate restore usage."))
    }
    setRestoreStatus(statsBuffer.current.unmatched || statsBuffer.current.exifFailed || statsBuffer.current.errors
      ? "Restore finished with issues"
      : "Restore finished")
    } catch (error) {
      const message = `Could not finish the restore: ${error instanceof Error ? error.message : String(error)}`
      console.error("Could not finish the restore. See the local report for details.")
      setRestoreStatus("Finalization failed")
      flushLogs([{ level: 'error', msg: message }])
      useToastStore.getState().addToast(message, "error", 10000)
    } finally {
      setIsProcessing(false)
      releaseRestoreLock()
    }
  }

  const handleSelectTakeout = async () => {
    if (takeoutLock) return
    if (typeof window === 'undefined' || !(window as any).showDirectoryPicker) {
      useToastStore.getState().addToast(
        "Your browser engine blocks local workspace streaming. Please migrate to Chromium.",
        "error",
        6000,
        "Browser Incompatible"
      )
      return
    }
    setTakeoutLock(true)
    try {
      const dirHandle = (await (window as unknown as { showDirectoryPicker: () => Promise<unknown> }).showDirectoryPicker()) as FileSystemDirectoryHandle

      const status = await queryHandlePermission(dirHandle, 'read')
      if (status === 'prompt') {
        setPendingFolderHandle(dirHandle)
        setModalContext('source')
      } else if (status === 'granted') {
        setTakeoutFolder(dirHandle)
        setZipFile(null)
        // Persist handle so it survives tab close
        saveHandles(dirHandle, outputFolder).catch(() => {})
      } else {
        useToastStore.getState().addToast(
          "Read access is unavailable for this folder. Choose another folder or open a Takeout ZIP.",
          "error",
          6000,
          "Cannot read this folder"
        )
      }
    } catch (error: unknown) {
      if (error instanceof DOMException && error.name === 'AbortError') return
      console.error('Could not select the Takeout folder.')
      useToastStore.getState().addToast(
        "Choose another folder or open a Takeout ZIP.",
        "error",
        6000,
        "Could not open the Takeout folder"
      )
    } finally {
      setTakeoutLock(false)
    }
  }

  const handleSelectOutput = async () => {
    if (outputLock) return
    if (typeof window === 'undefined' || !(window as any).showDirectoryPicker) {
      useToastStore.getState().addToast(
        "Your browser engine blocks local workspace streaming. Please migrate to Chromium.",
        "error",
        6000,
        "Browser Incompatible"
      )
      return
    }
    setOutputLock(true)
    try {
      const dirHandle = (await (window as unknown as { showDirectoryPicker: (options?: { mode?: 'read' | 'readwrite' }) => Promise<unknown> }).showDirectoryPicker({ mode: 'readwrite' })) as FileSystemDirectoryHandle

      const status = await queryHandlePermission(dirHandle, 'readwrite')
      if (status === 'prompt') {
        setPendingFolderHandle(dirHandle)
        setModalContext('destination')
      } else if (status === 'granted') {
        setOutputFolder(dirHandle)
        // Persist handle so it survives tab close
        saveHandles(takeoutFolder, dirHandle).catch(() => {})
      } else {
        useToastStore.getState().addToast(
          "Write access is unavailable for this folder. Choose another folder or download the results as a ZIP.",
          "error",
          6000,
          "Cannot save to this folder"
        )
      }
    } catch (error: unknown) {
      if (error instanceof DOMException && error.name === 'AbortError') return
      console.error('Could not select the output folder.')
      useToastStore.getState().addToast(
        "Choose another folder or download the results as a ZIP.",
        "error",
        6000,
        "Could not open the output folder"
      )
    } finally {
      setOutputLock(false)
    }
  }

  const handleModalConfirm = async () => {
    if (!pendingFolderHandle || !modalContext) return
    const targetMode = modalContext === 'source' ? 'read' : 'readwrite'
    try {
      const updatedStatus = await pendingFolderHandle.requestPermission({ mode: targetMode })
      if (updatedStatus === 'granted') {
        if (modalContext === 'source') {
          setTakeoutFolder(pendingFolderHandle)
          setZipFile(null)
          // Persist handle so it survives tab close
          saveHandles(pendingFolderHandle, outputFolder).catch(() => {})
        } else {
          setOutputFolder(pendingFolderHandle)
          // Persist handle so it survives tab close
          saveHandles(takeoutFolder, pendingFolderHandle).catch(() => {})
        }
      } else {
        useToastStore.getState().addToast(
          modalContext === 'source'
            ? "Read permission is required to scan Google Takeout files."
            : "Write permission is required to save restored files in this folder.",
          "warning"
        )
      }
    } catch {
      console.error("Native authorization request failed")
      useToastStore.getState().addToast("Native authorization request failed", "error")
    } finally {
      setPendingFolderHandle(null)
      setModalContext(null)
    }
  }

  const startProcessing = async (useZip: boolean = false) => {
    if (startupTaskRef.current || isProcessingRef.current || isProcessing) return;
    const task = (async () => {
      let acquired = false;
      try {
        await lockRestore();
        acquired = true;
        await startProcessingImpl(useZip);
      } catch (error) {
        const message = error instanceof Error ? error.message : String(error);
        useToastStore.getState().addToast(message, 'error', 10000);
      } finally {
        if (acquired && !pipelineLaunchedRef.current && !cancellingRef.current) releaseRestoreLock();
      }
    })();
    startupTaskRef.current = task;
    try { await task; } finally { if (startupTaskRef.current === task) startupTaskRef.current = null; }
  };

  const startProcessingImpl = async (useZip: boolean) => {
    currentSessionRef.current = null;
    const sourceName = zipFile ? zipFile.name : (takeoutFolder ? takeoutFolder.name : '');
    if (!sourceName) {
      console.warn("Cannot start processing: No source folder or ZIP file selected.");
      useToastStore.getState().addToast("Please select a Source Folder or ZIP archive first.", "error");
      return;
    }

    if (!outputFolder && !useZip) {
      console.warn("Cannot start processing: No destination folder selected.");
      useToastStore.getState().addToast("Please select a Destination Output Folder first.", "error");
      return;
    }

    try {
      if (takeoutFolder && outputFolder && !useZip) {
        const overlaps = await takeoutFolder.resolve(outputFolder) !== null || await outputFolder.resolve(takeoutFolder) !== null
        if (overlaps) {
          setPopupModal({
            title: "Choose a different output folder",
            type: "warning",
            message: "Choose separate source and output folders that do not contain one another."
          })
          return
        }
      }
    } catch {
      console.warn("Could not verify the source and output folders.")
      useToastStore.getState().addToast("Could not verify the source and output folders. Please select them again.", "error")
      return
    }

    let usedFiles = currentUsedFiles;
    if (!user) {
      try {
        usedFiles = (await ensureGuestUsageLoaded()).files;
      } catch (error) {
        console.error('Could not load guest usage');
        useToastStore.getState().addToast('Could not read saved guest usage. Check browser storage and try again.', 'error', 10000);
        return;
      }
    }
    if (!user && usedFiles >= GUEST_MAX_FILES) {
      setQuotaAlert({
        open: true,
        message: "You have reached the 100-file guest limit. Sign in for free to remove this limit. Your browser and device may still limit large restores."
      });
      return;
    }

    if (disposedRef.current) return
    if (currentUserUidRef.current !== (user?.uid || null)) {
      throw new Error('The signed-in account changed. Check your account and try again.');
    }
    resetReports(false)
    usageOwnerUidRef.current = user?.uid || null
    cancelForAccountChangeRef.current = () => cancelProcessing('account-change')
    setIsProcessing(true)
    isProcessingRef.current = true
    setIsPaused(false)
    isPausedRef.current = false
    setUseDeepExif(true)
    useDeepExifRef.current = true
    setZipMode(useZip)
    zipModeRef.current = useZip

    currentZipWriterRef.current = null
    currentZipBlobWriterRef.current = null
    currentZipBytesRef.current = 0
    currentZipPartRef.current = 1
    pendingZipUsageRef.current.take()
    pendingGuestZipUsageRef.current.take()

    setProgress(0)
    setStats({ scanned: 0, matched: 0, unmatched: 0, exifFailed: 0, errors: 0, total: 0 })
    statsBuffer.current = { scanned: 0, matched: 0, unmatched: 0, exifFailed: 0, errors: 0, total: 0 }
    totalBytesRef.current = 0
    logsBuffer.current = []
    setLogs([])
    setRestoreStatus("Scanning input source...")

    sessionBytesRef.current = 0
    sessionFilesRef.current = 0
    checkpointsRef.current.reset()
    setSessionBytes(0)
    setSessionFiles(0)
    setElapsedSeconds(0)
    setSpeedMBs('0.0')
    startTimeRef.current = Date.now()
    lastCommitTimeRef.current = Date.now()

    totalSessionBytesRef.current = 0
    historySessionIdRef.current = null

    const sessionUid = user?.uid || 'guest';
    const sessionId = `${sessionUid}_${Date.now()}`;
    sessionIdRef.current = sessionId;

    if (user) {
      const historyRef = doc(collection(db, 'recoveryHistory', user.uid, 'sessions'))
      historySessionIdRef.current = historyRef.id
      updateActiveSession('initializing', {
        startedAt: Date.now(),
        totalFiles: 0,
        scanned: 0,
        matched: 0,
        bytesProcessed: 0,
        currentFile: 'Scanning input source...'
      })

      setDoc(historyRef, {
        archiveName: 'Google Takeout export',
        timestamp: Date.now(),
        filesProcessed: 0,
        matched: 0,
        recovered: 0,
        failed: 0,
        bytesProcessed: 0,
        duration: 0,
        status: 'processing'
      }).catch(() => console.error("Failed to initialize recoveryHistory session"))
    }

    flushInterval.current = window.setInterval(() => {
      if (document.hidden) return
      requestAnimationFrame(() => {
        setStats({ ...statsBuffer.current })
        setProgress(progressBuffer.current)
        if (startTimeRef.current && isProcessingRef.current && !isPausedRef.current) {
          const elapsed = Math.max(1, Math.floor((Date.now() - startTimeRef.current) / 1000))
          setElapsedSeconds(elapsed)
          setSpeedMBs(((totalSessionBytesRef.current / 1048576) / elapsed).toFixed(2))
        }
        setSessionBytes(sessionBytesRef.current)
        setSessionFiles(sessionFilesRef.current)
        flushLogs()
      });
    }, 250)

    let sessionStarted = false;
    try {
      const session = await sessionManagerRef.current.startNewSession(
        sessionId,
        sessionUid,
        sourceName,
        zipFile || takeoutFolder!,
        useZip ? null : outputFolder,
        useZip ? 'zip' : 'folder'
      );
      sessionStarted = true;
      currentSessionRef.current = session;

      if (!isProcessingRef.current) return;

      const { count: totalFiles, totalBytes: scannedTotalBytes } = await sessionManagerRef.current.scanAndRegister((indexedCount) => {
        fileBuffer.current = `Indexing Takeout source... Found ${indexedCount} media files`;
      }, () => !isProcessingRef.current);

      if (!isProcessingRef.current) return;

      if (totalFiles === 0) {
        setIsProcessing(false)
        isProcessingRef.current = false
        setRestoreStatus("No supported media found")
        if (flushInterval.current) window.clearInterval(flushInterval.current)
        await sessionManagerRef.current.terminateSession('completed');
        releaseRestoreLock();
        return
      }

      statsBuffer.current.total = totalFiles;

      // Use the byte sum collected during scan — no second getAll() needed
      totalBytesRef.current = scannedTotalBytes;

      // Firestore can leave this write pending while offline.
      void updateActiveSession('processing', {
        totalFiles: totalFiles,
        currentFile: 'Starting restoration pipeline...'
      });

      if (!isProcessingRef.current) return;
      await processRestorePipeline(session, sessionManagerRef.current);

    } catch (err: any) {
      if (cancellingRef.current || disposedRef.current) return;
      console.error("Could not start the restore. See the local report for details.");
      const message = `Could not start the restore: ${err instanceof Error ? err.message : String(err)}`
      flushLogs([{ level: 'error', msg: message }])
      setRestoreStatus("Restore could not start")
      useToastStore.getState().addToast(message, "error", 10000)
      setIsProcessing(false)
      isProcessingRef.current = false
      if (flushInterval.current) window.clearInterval(flushInterval.current)
      workerPoolRef.current?.terminate()
      workerPoolRef.current = null
      await Promise.allSettled([...inFlightTasksRef.current])
      if (sessionStarted) {
        await sessionManagerRef.current.terminateSession('failed');
      } else {
        try {
          const active = await sessionManagerRef.current.getActiveSession();
          if (active) setPendingSession(active);
        } catch {
          console.error("Could not check saved restores after startup failed");
        }
      }
      if (!cancellingRef.current) releaseRestoreLock()
    }
  }

  const cancelProcessing = async (reason: 'user' | 'account-change' = 'user') => {
    if (!isProcessingRef.current) return
    const wasZipOutput = zipModeRef.current
    cancellingRef.current = true
    pipelineGenerationRef.current++
    isProcessingRef.current = false
    try {
    setActiveWorkersCount(0)

    if (startupTaskRef.current) await startupTaskRef.current

    // Stop worker jobs before waiting for file tasks to finish.
    if (workerPoolRef.current) {
      workerPoolRef.current.terminate()
      workerPoolRef.current = null
    }

    await Promise.allSettled([...inFlightTasksRef.current])

    if (currentZipWriterRef.current) {
      try {
        await currentZipWriterRef.current.close()
      } catch {
        console.error('Could not close the cancelled ZIP part.')
      }
      currentZipWriterRef.current = null
      currentZipBlobWriterRef.current = null
    }

    if (flushInterval.current) window.clearInterval(flushInterval.current)
    setIsPaused(false)
    isPausedRef.current = false
    setUseDeepExif(false)
    useDeepExifRef.current = false
    setZipMode(false)
    zipModeRef.current = false
    setRestoreStatus(reason === "account-change" ? "Restore stopped after account change" : "Restore cancelled")
    setLogs(prev => [...prev, { level: 'error', msg: reason === 'account-change' ? 'Processing stopped because the signed-in account changed. Check your output and keep your originals.' : 'Processing cancelled by user.' }])
    if (wasZipOutput) {
      const pending = pendingZipUsageRef.current.take()
      pendingGuestZipUsageRef.current.take()
      sessionBytesRef.current -= pending.bytes
      sessionFilesRef.current -= pending.files
      const message = 'The current ZIP part may not have been saved. Check your downloads and keep your originals.'
      setLogs(prev => [...prev, { level: 'error', msg: message }])
      useToastStore.getState().addToast(message, 'error', 10000)
    }

    const finalBytes = sessionBytesRef.current
    try {
      if (currentSessionRef.current) await sessionManagerRef.current.terminateSession('cancelled')
    } finally {
      await commitSessionUsage()
    }
    if (reason === 'account-change') return
    void updateActiveSession('cancelled', {
      currentFile: 'Cancelled',
      scanned: statsBuffer.current.scanned,
      matched: statsBuffer.current.matched,
      bytesProcessed: finalBytes
    })

    if (user) {
      void saveFinalHistory(user.uid, 'cancelled').catch(() => console.warn('Failed to sync the restore history'))
    }
    } catch (error) {
      const message = `Could not finish cancellation: ${error instanceof Error ? error.message : String(error)}`
      console.error("Could not finish cancellation. See the local report for details.")
      setLogs(prev => [...prev, { level: 'error', msg: message }])
      useToastStore.getState().addToast(message, "error", 10000)
    } finally {
      setStats({ ...statsBuffer.current })
      setIsProcessing(false)
      cancellingRef.current = false
      releaseRestoreLock()
    }
  }

  useEffect(() => {
    if (isProcessingRef.current && currentUserUidRef.current !== usageOwnerUidRef.current) {
      useToastStore.getState().addToast('Your account changed. Stopping the restore; check your output and keep your originals.', 'error', 10000)
      void cancelForAccountChangeRef.current?.()
    }
  }, [user?.uid])

  const pauseProcessing = () => {
    if (isProcessing && !isPaused) {
      setIsPaused(true)
      isPausedRef.current = true
      setLogs(prev => [...prev, { level: 'info', msg: 'Processing paused by user.' }])
      commitSessionUsage()
    }
  }

  const resumeProcessing = () => {
    if (isProcessing && isPaused) {
      setIsPaused(false)
      isPausedRef.current = false
      setLogs(prev => [...prev, { level: 'info', msg: 'Processing resumed by user.' }])
      if (resumeNextRef.current) {
        resumeNextRef.current()
      }
    }
  }

  /** Resets all restoration state so the user can start a fresh restore without a page reload. */
  const resetForNewRestore = () => {
    setTakeoutFolder(null)
    setOutputFolder(null)
    setZipFile(null)
    setIsProcessing(false)
    isProcessingRef.current = false
    setIsPaused(false)
    isPausedRef.current = false
    setProgress(0)
    setRestoreStatus('')
    setStats({ scanned: 0, matched: 0, unmatched: 0, exifFailed: 0, errors: 0, total: 0 })
    setLogs([])
    setZipMode(false)
    zipModeRef.current = false
    setActiveWorkersCount(0)
  }

  const getEstimatedRestoreTime = () => {
    if (isPaused) return "Paused";
    if (!stats.total) return "Scanning files…";

    const remainingFiles = stats.total - stats.scanned;
    if (remainingFiles <= 0) return "Finishing…";
    if (stats.scanned < 5 || elapsedSeconds < 2) return "Estimating…";

    const processedBytes = totalSessionBytesRef.current;
    const remainingBytes = Math.max(0, totalBytesRef.current - processedBytes);
    const secondsByFiles = (remainingFiles / stats.scanned) * elapsedSeconds;
    const secondsByBytes = processedBytes > 0 ? (remainingBytes / processedBytes) * elapsedSeconds : 0;
    const seconds = Math.ceil(Math.max(secondsByFiles, secondsByBytes));

    if (seconds < 15) return "Less than 15 seconds remaining";
    if (seconds < 60) return `About ${Math.round(seconds / 5) * 5} seconds remaining`;
    const minutes = Math.round(seconds / 60);
    return `About ${minutes} minute${minutes === 1 ? "" : "s"} remaining`;
  };

  const resetUserQuota = async () => {
    if (!user) return;
    
    const choice = window.prompt(
      "Choose a reset option (enter 1, 2, or 3):\n\n" +
      "1. Reset Cloud Profile Quota Only (sets usedBytes/Files to 0 in Firestore)\n" +
      "2. Reset Local Screen Session Only (clears progress & logs on the screen)\n" +
      "3. Reset Both (Complete Reset)"
    );
    
    if (!choice) return;
    const opt = choice.trim();
    if (opt !== '1' && opt !== '2' && opt !== '3') {
      useToastStore.getState().addToast("Invalid option selected. Reset cancelled.", "error");
      return;
    }

    try {
      if (opt === '1' || opt === '3') {
        const userRef = doc(db, 'users', user.uid);
        await setDoc(userRef, {
          usedBytes: 0,
          usedFiles: 0,
          totalBytesProcessed: 0,
          totalFilesProcessed: 0,
        }, { merge: true });
        await refreshUserData();
      }
      
      if (opt === '2' || opt === '3') {
        // Reset local active session counters on the UI
        statsBuffer.current = { scanned: 0, matched: 0, unmatched: 0, exifFailed: 0, errors: 0, total: 0 };
        setStats({ ...statsBuffer.current });
        setProgress(0);
        setLogs([]);
        sessionBytesRef.current = 0;
        sessionFilesRef.current = 0;
        checkpointsRef.current.reset();
        setSessionBytes(0);
        setSessionFiles(0);
        totalSessionBytesRef.current = 0;
      }
      
      useToastStore.getState().addToast("Reset completed successfully.", "success");
    } catch (err: any) {
      console.error("Failed to reset");
      useToastStore.getState().addToast("Failed to reset: " + err.message, "error");
    }
  };

  return {
    resetUserQuota,
    // Auth / plan
    user,
    userData,
    plan,
    isFreeUnlimited,
    limitFiles,
    limitBytes,
    currentUsedFiles,
    currentUsedBytes,
    formatByteSize,
    // Tool store state
    takeoutFolder,
    setTakeoutFolder,
    outputFolder,
    setOutputFolder,
    isProcessing,
    progress,
    restoreStatus,
    stats,
    logs,
    quotaAlert,
    setQuotaAlert,
    // Local state
    isPaused,
    useDeepExif,
    zipMode,
    maxWorkers,
    activeWorkersCount,
    popupModal,
    setPopupModal,
    zipFile,
    setZipFile,
    isDragOver,
    takeoutLock,
    outputLock,
    takeoutFolderStructure,
    zipFilesList,
    modalContext,
    setModalContext,
    pendingSession,
    canManagePendingSession: !!pendingSession && canManageSession(pendingSession, user?.uid || null),
    discardPendingSession,
    setPendingSession,
    logTab,
    setLogTab,
    sessionManagerRef,
    // Session tracking (for display)
    sessionBytes,
    sessionFiles,
    elapsedSeconds,
    speedMBs,
    downloadAuditLog,
    downloadIssuesLog,
    // Refs
    logContainerRef,
    // Handlers
    handleDragOver,
    handleDragLeave,
    handleDrop,
    handleSelectTakeout,
    handleSelectOutput,
    handleModalConfirm,
    handleReGrantPermissions,
    startProcessing,
    cancelProcessing,
    pauseProcessing,
    resumeProcessing,
    resetForNewRestore,
    getEstimatedRestoreTime,
  }
}

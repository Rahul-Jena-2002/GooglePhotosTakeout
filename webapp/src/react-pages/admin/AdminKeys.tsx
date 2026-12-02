import { useState, useEffect, useCallback } from "react"
import { doc, setDoc, onSnapshot } from "firebase/firestore"
import { db } from "../../firebase"
import { useAuth } from "../../contexts/AuthContext"
import { isEmulatorDevelopment, isSuperAdminEmail } from "../../lib/adminAuth"
import { useToastStore } from "../../store/useToastStore"
import { encrypt } from "../../lib/crypto"
import { Shield } from "lucide-react"
import { type KeyEntry, KEY_DEFINITIONS } from "../../components/admin/keys/types"
import { MekBanner } from "../../components/admin/keys/MekBanner"
import { useMasterEncryptionKey } from "../../components/admin/keys/useMasterEncryptionKey"
import { KeysHeader } from "../../components/admin/keys/KeysHeader"
import { InfoBanner } from "../../components/admin/keys/InfoBanner"
import { CategoryTabs } from "../../components/admin/keys/CategoryTabs"
import { KeysByCategory } from "../../components/admin/keys/KeysByCategory"
import { ConfigFilesSection } from "../../components/admin/keys/ConfigFilesSection"
import AdminLoading from "../../components/admin/layout/AdminLoading"

export default function AdminKeys() {
  const { user, adminData, loading: authLoading } = useAuth()
  const [entries, setEntries] = useState<KeyEntry[]>(
    KEY_DEFINITIONS.map(d => ({ ...d, value: "" }))
  )
  const [loadStatus, setLoadStatus] = useState<"loading" | "ready" | "failed">("loading")
  const [loadAttempt, setLoadAttempt] = useState(0)
  const [saving, setSaving] = useState<string | null>(null)
  const [activeCategory, setActiveCategory] = useState<string>("All")
  const isDev = isEmulatorDevelopment()
  const isSuperAdminEmailMatch = user?.emailVerified === true && isSuperAdminEmail(user.email)
  const hasAccess = isDev || isSuperAdminEmailMatch || adminData?.role === "SUPER_ADMIN"

  const accountId = isDev ? "emulator" : hasAccess && !authLoading ? user?.uid ?? null : null
  const { mekInput, setMekInput, mekKey, handleMekSubmit, handleMekClear } = useMasterEncryptionKey(accountId)

  const getKeyValue = (id: string, fallback: string) => {
    const entry = entries.find(e => e.id === id)
    return entry?.value ? entry.value : fallback
  }

  // ── Generated .env files ──
  const frontendEnvText = `# ── Firebase (Public — safe to expose in browser bundles) ──
PUBLIC_FIREBASE_API_KEY=${getKeyValue("firebase_api_key", "your-firebase-api-key")}
PUBLIC_FIREBASE_AUTH_DOMAIN=${getKeyValue("firebase_auth_domain", "your-project.firebaseapp.com")}
PUBLIC_FIREBASE_PROJECT_ID=${getKeyValue("firebase_project_id", "your-project-id")}
PUBLIC_FIREBASE_STORAGE_BUCKET=${getKeyValue("firebase_storage_bucket", "your-project.firebasestorage.app")}
PUBLIC_FIREBASE_MESSAGING_SENDER_ID=${getKeyValue("firebase_messaging_sender_id", "your-messaging-sender-id")}
PUBLIC_FIREBASE_APP_ID=${getKeyValue("firebase_app_id", "your-app-id")}
PUBLIC_FIREBASE_MEASUREMENT_ID=${getKeyValue("firebase_measurement_id", "G-XXXXXXXXXX")}

# ── Sentry (Public — rate-limited DSN) ──
PUBLIC_SENTRY_DSN=${getKeyValue("sentry_dsn", "https://xxxx@xxxx.ingest.sentry.io/xxxx")}`

  const localServerEnvText = `# PowerShell example: replace placeholders before running.
# The local server does not automatically load webapp/.env.
$env:GATEWAY_API_KEY = "your-gateway-api-key"
# $env:ENCRYPTION_KEY = "your-server-master-key"
# $env:DODO_TEST_API_KEY = "your-dodo-test-api-key"

# Start both Firebase emulators for the same demo project first.
$env:FIRESTORE_EMULATOR_HOST = "127.0.0.1:8080"
$env:FIREBASE_AUTH_EMULATOR_HOST = "127.0.0.1:9099"
$env:FIREBASE_PROJECT_ID = "demo-takeoutfix"
# node functions/local-server.js`

  const functionsConfigText = `# Configure GATEWAY_API_KEY, DODO_API_KEY, and ENCRYPTION_KEY
# through your deployment's server-side environment or secret configuration.
# Do not copy an enc:v1: Firestore value into a raw API-key variable.
# Verify the deployed function can read its configured secrets.`

  const indexNowKeyValue = getKeyValue("indexnow_key", "e107aca980264801af5ddd4a7fe361a3")
  const indexNowScriptText = `# In scripts/submit_indexnow.js — update INDEXNOW_KEY:
const INDEXNOW_KEY = "${indexNowKeyValue}";
# Also make sure public/${indexNowKeyValue}.txt exists and contains only the key.`

  // ── Load and Listen to keys in Firestore (Real-time Sync) ──
  useEffect(() => {
    setLoadStatus("loading")
    if (!hasAccess || (authLoading && !isDev)) return
    
    const fallbackVars: Record<string, string> = {
      firebase_api_key: import.meta.env.PUBLIC_FIREBASE_API_KEY || "",
      firebase_auth_domain: import.meta.env.PUBLIC_FIREBASE_AUTH_DOMAIN || "",
      firebase_project_id: import.meta.env.PUBLIC_FIREBASE_PROJECT_ID || "",
      firebase_storage_bucket: import.meta.env.PUBLIC_FIREBASE_STORAGE_BUCKET || "",
      firebase_messaging_sender_id: import.meta.env.PUBLIC_FIREBASE_MESSAGING_SENDER_ID || "",
      firebase_app_id: import.meta.env.PUBLIC_FIREBASE_APP_ID || "",
      firebase_measurement_id: import.meta.env.PUBLIC_FIREBASE_MEASUREMENT_ID || "",
      sentry_dsn: import.meta.env.PUBLIC_SENTRY_DSN || "",
      cloud_function_url: `https://us-central1-${import.meta.env.PUBLIC_FIREBASE_PROJECT_ID || "your-project-id"}.cloudfunctions.net/geminiToolGateway`,
    }

    let systemData: Record<string, any> = {}
    let secureData: Record<string, any> = {}
    let loadedSystem = false
    let loadedSecure = false
    let failed = false

    const updateEntries = () => {
      if (failed || !loadedSystem || !loadedSecure) return
      const snaps: Record<string, any> = {
        "settings/system": systemData,
        "settings/secure": secureData,
      }
      setEntries(KEY_DEFINITIONS.map(def => {
        const dbVal = snaps[def.firestorePath]?.[def.firestoreField] ?? ""
        const fallbackVal = fallbackVars[def.id] ?? ""
        return {
          ...def,
          value: dbVal || fallbackVal,
        }
      }))
      setLoadStatus("ready")
    }

    const onLoadError = () => {
      failed = true
      setLoadStatus("failed")
    }

    const unsubSystem = onSnapshot(doc(db, "settings", "system"), (snap) => {
      systemData = snap.exists() ? snap.data() : {}
      loadedSystem = true
      updateEntries()
    }, onLoadError)

    const unsubSecure = onSnapshot(doc(db, "settings", "secure"), (snap) => {
      secureData = snap.exists() ? snap.data() : {}
      loadedSecure = true
      updateEntries()
    }, onLoadError)

    return () => {
      unsubSystem()
      unsubSecure()
    }
  }, [hasAccess, authLoading, isDev, loadAttempt])

  // ── Save a single key to Firestore ──
  const handleSave = useCallback(async (id: string, value: string) => {
    setSaving(id)
    try {
      const def = KEY_DEFINITIONS.find(d => d.id === id)
      if (!def) return false

      let valueToSave = value.trim()
      if (def.sensitive && valueToSave && !valueToSave.startsWith("enc:v1:")) {
        if (mekKey) {
          valueToSave = await encrypt(valueToSave, mekKey)
        } else {
          useToastStore.getState().addToast("Unlock the master encryption key before saving a sensitive value.", "error")
          return false
        }
      }

      const [col, docId] = def.firestorePath.split("/")
      await setDoc(doc(db, col, docId), { [def.firestoreField]: valueToSave }, { merge: true })
      setEntries(prev => prev.map(e => e.id === id ? { ...e, value: valueToSave } : e))
      useToastStore.getState().addToast(`${def.label} saved successfully.`, "success")
      return true
    } catch (err: any) {
      useToastStore.getState().addToast("Failed to save key: " + err.message, "error")
      return false
    } finally {
      setSaving(null)
    }
  }, [mekKey])

  if (authLoading && !isDev) {
    return <AdminLoading message="Checking access to keys and secrets…" />
  }

  if (!hasAccess) {
    return (
      <div className="flex flex-col items-center justify-center py-24 text-center space-y-4">
        <Shield className="w-12 h-12 text-red-500" />
        <h2 className="text-xl font-bold text-foreground">Access Denied</h2>
        <p className="text-muted-foreground text-sm max-w-sm">
          You do not have the required permissions to view this page. Super Admin access only.
        </p>
      </div>
    )
  }

  if (loadStatus === "loading") return <AdminLoading message="Loading keys and secrets…" />

  if (loadStatus === "failed") {
    return (
      <section className="mx-auto w-full max-w-5xl space-y-4 px-6 py-10" aria-labelledby="keys-load-heading">
        <h1 id="keys-load-heading" className="text-2xl font-bold">Keys &amp; Secrets</h1>
        <p role="alert">Could not load the key configuration.</p>
        <button
          type="button"
          className="btn-monochrome-primary min-h-11 rounded-md px-4 text-sm font-semibold"
          onClick={() => {
            setLoadStatus("loading")
            setLoadAttempt(attempt => attempt + 1)
          }}
        >
          Retry loading keys
        </button>
      </section>
    )
  }

  const totalKeys = entries.length
  const configuredKeys = entries.filter(e => Boolean(e.value)).length
  const missingKeys = totalKeys - configuredKeys

  return (
    <div className="relative font-sans space-y-8 t-text-primary">
      <KeysHeader totalKeys={totalKeys} missingKeys={missingKeys} />

      <MekBanner
        unlocked={mekKey !== null}
        mekInput={mekInput}
        onMekInputChange={setMekInput}
        onMekInputKeyDown={(e) => e.key === "Enter" && handleMekSubmit()}
        onSubmit={handleMekSubmit}
        onClear={handleMekClear}
      />

      <InfoBanner />

      <CategoryTabs
        activeCategory={activeCategory}
        entries={entries}
        onSelectCategory={setActiveCategory}
      />

      <KeysByCategory
        activeCategory={activeCategory}
        entries={entries}
        saving={saving}
        mekKey={mekKey}
        onSave={handleSave}
      />

      <ConfigFilesSection
        frontendEnvText={frontendEnvText}
        localServerEnvText={localServerEnvText}
        functionsConfigText={functionsConfigText}
        indexNowScriptText={indexNowScriptText}
      />
    </div>
  )
}

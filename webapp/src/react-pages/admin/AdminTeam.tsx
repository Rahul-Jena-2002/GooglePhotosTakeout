import { useEffect, useState, useRef } from "react"
import {
  collection, onSnapshot, doc, updateDoc,
  addDoc, serverTimestamp, query, where, getDocs, getDocsFromServer, writeBatch, Timestamp
} from "firebase/firestore"
import { db } from "../../firebase"
import { useAuth, type AdminData, type AdminRole } from "../../contexts/AuthContext"
import {
  Users2, ShieldCheck, Trash2, Wifi, WifiOff,
  UserPlus, X, Mail, ChevronDown, Clock, RotateCcw,
  Send, Check, AlertCircle, Copy
} from "lucide-react"
import { useToastStore } from "../../store/useToastStore"
import { createAdminInviteNotification, sendAdminInviteEmail } from "../../lib/adminNotify"
import { isSuperAdminEmail } from "../../lib/adminAuth"
import { UserAvatar } from "../../components/common/UserAvatar"
import { Skeleton } from "../../components/ui/skeleton"

// ─── Types ────────────────────────────────────────────────────────────────────

interface AdminInvite {
  id: string
  email: string
  role: AdminRole
  invitedBy: string
  invitedByName: string
  createdAt: Timestamp | null
  status: 'pending' | 'accepted' | 'revoked'
  expiresAt: Timestamp | null
}

type ListStatus = "loading" | "ready" | "failed"

function TeamListStatus({ status, label, retry }: { status: ListStatus; label: string; retry: () => void }) {
  return (
    <div className="space-y-3 px-6 py-5 text-sm text-muted-foreground">
      {status === "loading" ? (
        <>
          <p role="status">Loading {label}…</p>
          <Skeleton aria-hidden="true" className="h-10 w-full" />
        </>
      ) : (
        <>
          <p role="alert">Could not load {label}.</p>
          <button type="button" onClick={retry} className="rounded-md border border-border px-3 py-2 font-medium text-foreground hover:bg-muted">
            Retry
          </button>
        </>
      )}
    </div>
  )
}

// ─── Constants ────────────────────────────────────────────────────────────────

const ALL_ROLES: AdminRole[] = ['ADMIN', 'SUPPORT', 'MODERATOR', 'DEVELOPER', 'SUPER_ADMIN']

const ROLE_COLORS: Record<AdminRole, string> = {
  SUPER_ADMIN: "admin-role-super-admin px-1.5 py-0.5",
  ADMIN:       "admin-role-admin px-1.5 py-0.5",
  SUPPORT:     "admin-role-support px-1.5 py-0.5",
  MODERATOR:   "admin-role-moderator px-1.5 py-0.5",
  DEVELOPER:   "admin-role-developer px-1.5 py-0.5",
}

const ROLE_DESCRIPTIONS: Record<AdminRole, string> = {
  SUPER_ADMIN: "Full access — manage team, settings, secrets",
  ADMIN:       "Access to users, tickets, revenue, statistics",
  SUPPORT:     "Access to tickets and user support tools only",
  MODERATOR:   "Access to reviews and content moderation only",
  DEVELOPER:   "Access to developer tools and system diagnostic settings",
}

const STATUS_DOT: Record<string, string> = {
  online:  "bg-zinc-100 dark:bg-white border border-zinc-400 dark:border-transparent shadow-sm",
  idle:    "bg-zinc-450 dark:bg-zinc-500",
  offline: "bg-zinc-700 dark:bg-zinc-800",
}

// ─── Helpers ──────────────────────────────────────────────────────────────────

function formatRelative(ts: Timestamp | null): string {
  if (!ts) return "—"
  const ms = ts.toMillis()
  const diff = Date.now() - ms
  const mins = Math.floor(diff / 60000)
  if (mins < 1) return "Just now"
  if (mins < 60) return `${mins}m ago`
  const hrs = Math.floor(mins / 60)
  if (hrs < 24) return `${hrs}h ago`
  return new Date(ms).toLocaleDateString()
}

function isExpired(ts: Timestamp | null, now: number): boolean {
  if (!ts) return false
  return now > ts.toMillis()
}

// ─── Invite Modal ─────────────────────────────────────────────────────────────

interface InviteModalProps {
  onClose: () => void
  onSend: (email: string, role: AdminRole) => Promise<void>
  existingEmails: string[]
}

function InviteModal({ onClose, onSend, existingEmails }: InviteModalProps) {
  const [email, setEmail] = useState("")
  const [role, setRole] = useState<AdminRole>("SUPPORT")
  const [sending, setSending] = useState(false)
  const [error, setError] = useState("")
  const inputRef = useRef<HTMLInputElement>(null)

  useEffect(() => { inputRef.current?.focus() }, [])

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault()
    setError("")
    const trimmed = email.trim().toLowerCase()
    if (!trimmed || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(trimmed)) {
      setError("Please enter a valid email address.")
      return
    }
    if (existingEmails.includes(trimmed)) {
      setError("This person is already an admin or has a pending invite.")
      return
    }
    setSending(true)
    try {
      await onSend(trimmed, role)
      onClose()
    } catch (err: unknown) {
      setError(err instanceof Error ? err.message : "Failed to send invite.")
    } finally {
      setSending(false)
    }
  }

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center p-4" onClick={onClose}>
      <div className="absolute inset-0 bg-black/70" />
      <div
        className="relative bg-zinc-950 border border-zinc-800 rounded-2xl w-full max-w-md shadow-md"
        onClick={e => e.stopPropagation()}
      >
        {/* Header */}
        <div className="flex items-center justify-between px-6 pt-6 pb-4 border-b border-zinc-800/60">
          <div className="flex items-center gap-3">
            <div className="w-9 h-9 rounded-xl bg-indigo-500/10 border border-indigo-500/20 flex items-center justify-center">
              <UserPlus className="w-4 h-4 text-indigo-400" />
            </div>
            <div>
              <h2 className="text-sm font-bold text-white">Invite Team Member</h2>
              <p className="text-[11px] text-zinc-500 mt-0.5">Send a role-specific invitation</p>
            </div>
          </div>
          <button
            onClick={onClose}
            className="p-1.5 rounded-lg text-zinc-500 hover:text-zinc-200 hover:bg-zinc-800 transition-all"
          >
            <X className="w-4 h-4" />
          </button>
        </div>

        {/* Form */}
        <form onSubmit={handleSubmit} className="px-6 py-5 space-y-5">
          {/* Email */}
          <div className="space-y-1.5">
            <label className="block text-xs font-semibold text-zinc-400 uppercase tracking-wider">
              Email Address
            </label>
            <div className="relative">
              <Mail className="absolute left-3 top-1/2 -translate-y-1/2 w-4 h-4 text-zinc-500" />
              <input
                ref={inputRef}
                type="email"
                value={email}
                onChange={e => { setEmail(e.target.value); setError("") }}
                placeholder="colleague@example.com"
                className="w-full bg-zinc-900 border border-zinc-700 focus:border-indigo-500/60 focus:outline-none rounded-lg pl-9 pr-3 py-2.5 text-sm text-zinc-100 placeholder:text-zinc-600 transition-colors"
              />
            </div>
          </div>

          {/* Role Selector */}
          <div className="space-y-1.5">
            <label className="block text-xs font-semibold text-zinc-400 uppercase tracking-wider">
              Assign Role
            </label>
            <div className="grid grid-cols-2 gap-2">
              {ALL_ROLES.filter(r => r !== 'SUPER_ADMIN').map(r => (
                <button
                  key={r}
                  type="button"
                  onClick={() => setRole(r)}
                  className={`text-left p-3 rounded-xl border transition-all ${
                    role === r
                      ? 'border-indigo-500/50 bg-indigo-500/10'
                      : 'border-zinc-800 bg-zinc-900/40 hover:border-zinc-600'
                  }`}
                >
                  <div className="flex items-center gap-1.5 mb-1">
                    {role === r && <Check className="w-3 h-3 text-indigo-400 flex-shrink-0" />}
                    <span className={`text-xs font-bold uppercase tracking-wide ${role === r ? 'text-indigo-300' : 'text-zinc-300'}`}>
                      {r.replace('_', ' ')}
                    </span>
                  </div>
                  <p className="text-[10px] text-zinc-500 leading-tight">{ROLE_DESCRIPTIONS[r]}</p>
                </button>
              ))}
            </div>
            {/* SUPER_ADMIN — separate high-risk row */}
            <button
              type="button"
              onClick={() => setRole('SUPER_ADMIN')}
              className={`w-full text-left p-3 rounded-xl border transition-all ${
                role === 'SUPER_ADMIN'
                  ? 'border-amber-500/40 bg-amber-500/5'
                  : 'border-zinc-800 bg-zinc-900/40 hover:border-zinc-600'
              }`}
            >
              <div className="flex items-center gap-1.5">
                {role === 'SUPER_ADMIN' && <Check className="w-3 h-3 text-amber-400 flex-shrink-0" />}
                <span className={`text-xs font-bold uppercase tracking-wide ${role === 'SUPER_ADMIN' ? 'text-amber-300' : 'text-zinc-300'}`}>
                  Super Admin
                </span>
                <span className="ml-auto text-[10px] text-amber-600 font-bold uppercase tracking-wide">High Risk</span>
              </div>
              <p className="text-[10px] text-zinc-500 leading-tight mt-1">{ROLE_DESCRIPTIONS['SUPER_ADMIN']}</p>
            </button>
          </div>

          {/* Error */}
          {error && (
            <div className="flex items-center gap-2 text-xs text-red-400 bg-red-500/10 border border-red-500/20 rounded-lg px-3 py-2.5">
              <AlertCircle className="w-3.5 h-3.5 flex-shrink-0" />
              {error}
            </div>
          )}

          {/* Buttons */}
          <div className="flex gap-2 pt-1">
            <button
              type="button"
              onClick={onClose}
              className="flex-1 py-2.5 rounded-xl border border-zinc-700 text-sm text-zinc-400 font-semibold hover:bg-zinc-800 hover:text-zinc-200 transition-all"
            >
              Cancel
            </button>
            <button
              type="submit"
              disabled={sending}
              className="flex-1 py-2.5 rounded-xl bg-indigo-600 hover:bg-indigo-500 disabled:opacity-50 disabled:cursor-not-allowed text-sm text-white font-bold transition-all flex items-center justify-center gap-2"
            >
              {sending ? (
                <><RotateCcw className="w-3.5 h-3.5 animate-spin" /> Sending...</>
              ) : (
                <><Send className="w-3.5 h-3.5" /> Send Invite</>
              )}
            </button>
          </div>
        </form>
      </div>
    </div>
  )
}

// ─── Role Change Dropdown ─────────────────────────────────────────────────────

interface RoleDropdownProps {
  admin: AdminData
  currentUserUid: string
  isRootAdmin: boolean
  onRoleChange: (admin: AdminData, newRole: AdminRole) => Promise<void>
}

function RoleDropdown({ admin, currentUserUid, isRootAdmin, onRoleChange }: RoleDropdownProps) {
  const [open, setOpen] = useState(false)
  const [saving, setSaving] = useState(false)
  const ref = useRef<HTMLDivElement>(null)

  useEffect(() => {
    const handler = (e: MouseEvent) => {
      if (ref.current && !ref.current.contains(e.target as Node)) setOpen(false)
    }
    document.addEventListener("mousedown", handler)
    return () => document.removeEventListener("mousedown", handler)
  }, [])

  const isSelf = admin.uid === currentUserUid
  const isProtectedRoot = isSuperAdminEmail(admin.email)

  if (isSelf || (isProtectedRoot && !isRootAdmin)) {
    return (
      <span className={`inline-flex items-center px-2 py-1 rounded-md text-xs font-bold uppercase border ${ROLE_COLORS[admin.role]}`}>
        {admin.role.replace("_", " ")}
      </span>
    )
  }

  return (
    <div className="relative" ref={ref}>
      <button
        onClick={() => setOpen(o => !o)}
        disabled={saving}
        className={`inline-flex items-center gap-1.5 px-2 py-1 rounded-md text-xs font-bold uppercase border transition-all ${ROLE_COLORS[admin.role]} hover:opacity-80`}
      >
        {saving && <RotateCcw className="w-2.5 h-2.5 animate-spin" />}
        {admin.role.replace("_", " ")}
        <ChevronDown className={`w-2.5 h-2.5 transition-transform ${open ? 'rotate-180' : ''}`} />
      </button>

      {open && (
        <div className="absolute top-full mt-1.5 left-0 z-20 bg-zinc-900 border border-zinc-700 rounded-xl shadow-md overflow-hidden w-44 py-1">
          {ALL_ROLES.map(r => (
            <button
              key={r}
              onClick={async () => {
                setOpen(false)
                setSaving(true)
                await onRoleChange(admin, r)
                setSaving(false)
              }}
              className={`w-full text-left px-3 py-2 text-xs font-bold uppercase tracking-wide transition-colors hover:bg-zinc-800 ${r === admin.role ? 'text-indigo-400 bg-indigo-500/5' : 'text-zinc-300'}`}
            >
              {r.replace("_", " ")}
            </button>
          ))}
        </div>
      )}
    </div>
  )
}

// ─── Main Component ───────────────────────────────────────────────────────────

export default function AdminTeam() {
  const { adminData, user } = useAuth()
  const [admins, setAdmins] = useState<AdminData[]>([])
  const [invites, setInvites] = useState<AdminInvite[]>([])
  const [adminsStatus, setAdminsStatus] = useState<ListStatus>("loading")
  const [invitesStatus, setInvitesStatus] = useState<ListStatus>("loading")
  const [adminsAttempt, setAdminsAttempt] = useState(0)
  const [invitesAttempt, setInvitesAttempt] = useState(0)
  const [now, setNow] = useState(() => Date.now())
  const [showInviteModal, setShowInviteModal] = useState(false)

  const isRootAdmin = user?.emailVerified === true && isSuperAdminEmail(user.email)
  const isSuperAdmin = adminData?.role === "SUPER_ADMIN" || isRootAdmin
  const canInvite = isSuperAdmin && adminsStatus === "ready" && invitesStatus === "ready"
  const addToast = useToastStore.getState().addToast

  // ── Realtime listeners ────────────────────────────────────────────────────

  useEffect(() => {
    const timer = window.setInterval(() => setNow(Date.now()), 60000)
    return () => window.clearInterval(timer)
  }, [])

  useEffect(() => {
    const unsub = onSnapshot(collection(db, "admins"), { includeMetadataChanges: true }, (snap) => {
      if (snap.metadata.fromCache || snap.metadata.hasPendingWrites) return
      setAdmins(snap.docs.map(d => ({ ...d.data(), uid: d.id } as AdminData)))
      setAdminsStatus("ready")
    }, () => {
      setAdmins([])
      setAdminsStatus("failed")
      setShowInviteModal(false)
    })
    return () => unsub()
  }, [adminsAttempt])

  useEffect(() => {
    if (!isSuperAdmin) {
      setInvites([])
      setInvitesStatus("loading")
      setShowInviteModal(false)
      return
    }
    const q = query(collection(db, "adminInvites"), where("status", "==", "pending"))
    const unsub = onSnapshot(q, { includeMetadataChanges: true }, (snap) => {
      if (snap.metadata.fromCache || snap.metadata.hasPendingWrites) return
      setInvites(snap.docs.map(d => ({ ...d.data(), id: d.id } as AdminInvite)))
      setInvitesStatus("ready")
    }, () => {
      setInvites([])
      setInvitesStatus("failed")
      setShowInviteModal(false)
    })
    return () => unsub()
  }, [isSuperAdmin, invitesAttempt])

  // ── Actions ───────────────────────────────────────────────────────────────

  const handleRemove = async (admin: AdminData) => {
    if (admin.uid === user?.uid) {
      addToast("You cannot remove yourself.", "error"); return
    }
    // Prevent anyone other than Rahul from removing Rahul:
    if (isSuperAdminEmail(admin.email) && !isRootAdmin) {
      addToast("Primary Super Admin (Rahul) cannot be removed.", "error"); return
    }
    if (!confirm(`Remove ${admin.displayName} from the admin team?`)) return
    try {
      const email = admin.email?.trim().toLowerCase()
      if (!email) {
        addToast("Cannot remove this administrator: their email address is missing.", "error")
        return
      }
      const snapshot = await getDocsFromServer(
        query(collection(db, "adminInvites"), where("status", "==", "pending"))
      )
      const pending = snapshot.docs.filter(invite =>
        typeof invite.data().email === "string" && invite.data().email.trim().toLowerCase() === email
      )
      if (pending.length > 499) {
        addToast("Cannot remove this administrator: too many pending invitations need review.", "error")
        return
      }
      const batch = writeBatch(db)
      for (const invite of pending) batch.update(invite.ref, { status: "revoked" })
      batch.delete(doc(db, "admins", admin.uid))
      await batch.commit()
      await updateDoc(doc(db, "users", admin.uid), { isAdmin: false }).catch(console.warn)
      addToast(`${admin.displayName} removed from the team.`, "success")
    } catch (e) {
      console.error(e)
      addToast("Could not confirm the removal. Check your connection and refresh the team list.", "error")
    }
  }

  const handleRoleChange = async (admin: AdminData, newRole: AdminRole) => {
    // Prevent anyone other than Rahul from modifying Rahul's role:
    if (isSuperAdminEmail(admin.email) && !isRootAdmin) {
      addToast("Primary Super Admin's role cannot be modified.", "error"); return
    }
    try {
      await updateDoc(doc(db, "admins", admin.uid), { role: newRole })
      addToast(`${admin.displayName}'s role updated to ${newRole.replace("_", " ")}.`, "success")
    } catch (e) {
      console.error(e)
      addToast("Failed to update role.", "error")
    }
  }

  const handleSendInvite = async (email: string, role: AdminRole) => {
    // Check for duplicate pending invite
    const existing = await getDocs(
      query(collection(db, "adminInvites"), where("email", "==", email), where("status", "==", "pending"))
    )
    if (!existing.empty) throw new Error("A pending invite already exists for this email.")

    const inviterName = user?.displayName ?? adminData?.displayName ?? "Admin"
    const expiresAt = Timestamp.fromMillis(Date.now() + 72 * 60 * 60 * 1000)

    // 1. Write invite record to Firestore
    const inviteRef = await addDoc(collection(db, "adminInvites"), {
      email,
      role,
      invitedBy: user?.uid ?? "unknown",
      invitedByName: inviterName,
      createdAt: serverTimestamp(),
      expiresAt,
      status: "pending",
    })

    // 2. Write in-app notification (real-time bell badge for logged-in user and inviter)
    let notificationConfirmed = false
    try {
      await createAdminInviteNotification(email, role, inviterName, expiresAt, inviteRef.id, user?.email || adminData?.email)
      notificationConfirmed = true
    } catch {
      console.warn("[AdminTeam] In-app notification could not be confirmed.")
    }

    // 3. Send email via EmailJS
    const emailResult = await sendAdminInviteEmail(email, role, inviterName, expiresAt, inviteRef.id)

    const notificationStatus = notificationConfirmed
      ? "In-app notification created."
      : "In-app notification could not be confirmed."
    const emailStatus = emailResult.success ? "Email submitted." : emailResult.error
    addToast(
      `Invite created for ${email}. ${notificationStatus} ${emailStatus}`,
      notificationConfirmed && emailResult.success ? "success" : "warning"
    )
  }

  const handleRevokeInvite = async (invite: AdminInvite) => {
    if (!confirm(`Revoke invite for ${invite.email}?`)) return
    try {
      await updateDoc(doc(db, "adminInvites", invite.id), { status: "revoked" })
      addToast(`Invite for ${invite.email} revoked.`, "success")
    } catch (e) {
      console.error(e)
      addToast("Failed to revoke invite.", "error")
    }
  }

  const blockedEmails = [
    ...admins.map(a => a.email.toLowerCase()),
    ...invites.map(i => i.email.toLowerCase()),
  ]

  const pendingInvites = invites.filter(i => !isExpired(i.expiresAt, now))
  const expiredInvites = invites.filter(i => isExpired(i.expiresAt, now))

  return (
    <div className="space-y-8">
      {/* ── Header ── */}
      <div className="flex flex-col sm:flex-row sm:items-end justify-between gap-4">
        <div>
          <h1 className="text-2xl font-bold tracking-tight text-zinc-900 dark:text-white flex items-center gap-3">
            <Users2 className="w-6 h-6 text-zinc-500 dark:text-zinc-400" /> Admin Team
          </h1>
          <p className="text-zinc-600 dark:text-zinc-400 text-sm mt-1">
            Manage admin accounts, roles, and send role-specific invitations.
          </p>
        </div>
        {isSuperAdmin && (
          <button
            onClick={() => setShowInviteModal(true)}
            disabled={!canInvite}
            className="btn-admin-primary whitespace-nowrap disabled:opacity-50"
          >
            <UserPlus className="w-4 h-4" />
            <span>Invite Member</span>
          </button>
        )}
      </div>

      {/* ── Active Admins Table ── */}
      <div>
        <div className="flex items-center gap-2 mb-3">
          <h2 className="text-xs font-bold uppercase tracking-widest text-zinc-500">Active Team</h2>
          {adminsStatus === "ready" && <span className="text-xs text-zinc-500">({admins.length})</span>}
        </div>
        <p className="text-xs text-zinc-500 dark:text-zinc-400">Status is last reported and may be out of date after sign-out or a connection loss.</p>
        <div className="admin-panel-card rounded-xl overflow-hidden">
          <div className="w-full overflow-x-auto">
            <table className="w-full text-left text-sm">
              <thead className="bg-zinc-50 dark:bg-zinc-950/50 border-b border-zinc-200 dark:border-zinc-800 text-zinc-700 dark:text-zinc-400">
                <tr>
                  <th className="px-6 py-3 font-medium">Admin</th>
                  <th className="px-6 py-3 font-medium">Role</th>
                  <th className="px-6 py-3 font-medium" title="Status may be out of date after a connection loss or sign-out.">Last reported status</th>
                  <th className="px-6 py-3 font-medium">Status updated</th>
                  {isSuperAdmin && <th className="px-6 py-3 font-medium text-right">Actions</th>}
                </tr>
              </thead>
              <tbody className="divide-y divide-zinc-200 dark:divide-zinc-800">
                {adminsStatus !== "ready" ? (
                  <tr>
                    <td colSpan={isSuperAdmin ? 5 : 4}>
                      <TeamListStatus status={adminsStatus} label="the admin team" retry={() => {
                        setAdminsStatus("loading")
                        setAdminsAttempt(attempt => attempt + 1)
                      }} />
                    </td>
                  </tr>
                ) : admins.length === 0 ? (
                  <tr>
                    <td colSpan={isSuperAdmin ? 5 : 4} className="px-6 py-8 text-center text-zinc-500">
                      No admin accounts found.
                    </td>
                  </tr>
                ) : (
                  admins.map((a) => (
                    <tr key={a.uid} className="hover:bg-zinc-50 dark:hover:bg-zinc-800/30 transition-colors">
                      <td className="px-6 py-4">
                        <div className="flex items-center gap-3">
                          <div className="relative flex-shrink-0">
                            <UserAvatar src={a.photoURL} name={a.displayName} className="w-9 h-9" />
                            <span className={`absolute -bottom-0.5 -right-0.5 w-2.5 h-2.5 rounded-full border-2 border-zinc-900 ${STATUS_DOT[a.status] || "bg-zinc-600"}`} />
                          </div>
                          <div>
                            <div className="font-medium text-zinc-900 dark:text-zinc-100 flex items-center gap-2">
                              {a.displayName}
                              {a.uid === user?.uid && (
                                <span className="text-[10px] you-badge px-1.5 py-0.5 rounded">You</span>
                              )}
                            </div>
                            <div className="text-xs text-zinc-500">{a.email}</div>
                          </div>
                        </div>
                      </td>
                      <td className="px-6 py-4">
                        {isSuperAdmin ? (
                          <RoleDropdown
                            admin={a}
                            currentUserUid={user?.uid ?? ""}
                            isRootAdmin={isRootAdmin}
                            onRoleChange={handleRoleChange}
                          />
                        ) : (
                          <span className={`inline-flex items-center px-2 py-1 rounded-md text-xs font-bold uppercase border ${ROLE_COLORS[a.role]}`}>
                            {a.role.replace("_", " ")}
                          </span>
                        )}
                      </td>
                      <td className="px-6 py-4">
                        <div className="flex items-center gap-2">
                          {a.status === "offline" ? (
                            <WifiOff className="w-3.5 h-3.5 text-zinc-400" />
                          ) : (
                            <Wifi className={`w-3.5 h-3.5 ${a.status === "online" ? "text-emerald-500" : "text-zinc-400"}`} />
                          )}
                          <span className={`text-xs capitalize ${a.status === "online" ? "text-emerald-600 dark:text-emerald-400 font-bold" : "text-zinc-500"}`}>
                            {a.status}
                          </span>
                        </div>
                      </td>
                      <td className="px-6 py-4 text-zinc-500 text-xs">
                        {a.lastSeen ? new Date(a.lastSeen).toLocaleString() : "Never"}
                      </td>
                      {isSuperAdmin && (
                        <td className="px-6 py-4 text-right">
                          {a.uid !== user?.uid && (!isSuperAdminEmail(a.email) || isRootAdmin) && (
                            <button
                              onClick={() => handleRemove(a)}
                              className="text-zinc-400 hover:text-red-500 transition-colors p-1.5 rounded-lg hover:bg-red-50 dark:hover:bg-red-500/10 cursor-pointer"
                              title="Remove from team"
                            >
                              <Trash2 className="w-4 h-4" />
                            </button>
                          )}
                        </td>
                      )}
                    </tr>
                  ))
                )}
              </tbody>
            </table>
          </div>
        </div>
      </div>

      {/* ── Pending Invitations (SUPER_ADMIN only) ── */}
      {isSuperAdmin && (
        <div>
          <div className="flex items-center gap-2 mb-3">
            <Clock className="w-3.5 h-3.5 text-zinc-500" />
            <h2 className="text-xs font-bold uppercase tracking-widest text-zinc-500">Pending Invitations</h2>
            {pendingInvites.length > 0 && (
              <span className="text-[10px] font-bold px-1.5 py-0.5 rounded bg-indigo-50 dark:bg-indigo-500/15 text-indigo-700 dark:text-indigo-400 border border-indigo-200 dark:border-indigo-500/20">
                {pendingInvites.length}
              </span>
            )}
          </div>

          <div className="admin-panel-card rounded-xl overflow-hidden">
            {invitesStatus !== "ready" ? (
              <TeamListStatus status={invitesStatus} label="pending invitations" retry={() => {
                setInvitesStatus("loading")
                setInvitesAttempt(attempt => attempt + 1)
              }} />
            ) : pendingInvites.length === 0 ? (
              <div className="px-6 py-8 text-center">
                <div className="w-10 h-10 rounded-full bg-zinc-100 dark:bg-zinc-800/60 border border-zinc-200 dark:border-zinc-700/40 flex items-center justify-center mx-auto mb-3">
                  <Mail className="w-4 h-4 text-zinc-500" />
                </div>
                <p className="text-zinc-700 dark:text-zinc-400 text-sm font-medium">No pending invitations</p>
                <p className="text-zinc-500 text-xs mt-1">Click &ldquo;Invite Member&rdquo; to send a role-specific invite.</p>
              </div>
            ) : (
              <div className="w-full overflow-x-auto">
                <table className="w-full text-left text-sm">
                  <thead className="bg-zinc-50 dark:bg-zinc-950/50 border-b border-zinc-200 dark:border-zinc-800 text-zinc-700 dark:text-zinc-400">
                    <tr>
                      <th className="px-6 py-3 font-medium">Email</th>
                      <th className="px-6 py-3 font-medium">Role</th>
                      <th className="px-6 py-3 font-medium">Invited By</th>
                      <th className="px-6 py-3 font-medium">Sent</th>
                      <th className="px-6 py-3 font-medium">Expires</th>
                      <th className="px-6 py-3 font-medium text-right">Revoke</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-zinc-200 dark:divide-zinc-800">
                    {pendingInvites.map((inv) => (
                      <tr key={inv.id} className="hover:bg-zinc-50 dark:hover:bg-zinc-800/30 transition-colors">
                        <td className="px-6 py-4">
                          <div className="flex items-center gap-2.5">
                            <div className="w-8 h-8 rounded-full bg-indigo-500/10 border border-indigo-500/20 flex items-center justify-center flex-shrink-0">
                              <Mail className="w-3.5 h-3.5 text-indigo-400" />
                            </div>
                            <span className="text-zinc-900 dark:text-zinc-200 font-medium">{inv.email}</span>
                          </div>
                        </td>
                        <td className="px-6 py-4">
                          <span className={`inline-flex items-center px-2 py-1 rounded-md text-xs font-bold uppercase border ${ROLE_COLORS[inv.role]}`}>
                            {inv.role.replace("_", " ")}
                          </span>
                        </td>
                        <td className="px-6 py-4 text-zinc-600 dark:text-zinc-400 text-xs">{inv.invitedByName}</td>
                        <td className="px-6 py-4 text-zinc-500 text-xs">{formatRelative(inv.createdAt)}</td>
                        <td className="px-6 py-4 text-xs">
                          {inv.expiresAt ? (
                            <span className="text-amber-600 dark:text-amber-400">
                              {new Date(inv.expiresAt.toMillis()).toLocaleDateString()}&nbsp;
                              ({Math.max(0, Math.ceil((inv.expiresAt.toMillis() - now) / 3600000))}h left)
                            </span>
                          ) : "—"}
                        </td>
                        <td className="px-6 py-4 text-right">
                          <div className="flex items-center justify-end gap-1">
                            <button
                              onClick={() => {
                                const inviteUrl = `${window.location.origin}/auth?invite=${inv.id}&email=${encodeURIComponent(inv.email)}`;
                                navigator.clipboard.writeText(inviteUrl);
                                addToast(`Copied invite URL for ${inv.email} to clipboard!`, "success");
                              }}
                              className="text-zinc-400 hover:text-zinc-900 dark:hover:text-white transition-colors p-1.5 rounded-lg hover:bg-zinc-100 dark:hover:bg-zinc-800 cursor-pointer"
                              title="Copy Invite URL to clipboard"
                            >
                              <Copy className="w-4 h-4" />
                            </button>
                            <button
                              onClick={() => handleRevokeInvite(inv)}
                              className="text-zinc-400 hover:text-red-600 dark:hover:text-red-400 transition-colors p-1.5 rounded-lg hover:bg-red-50 dark:hover:bg-red-950/30 cursor-pointer"
                              title="Revoke invite"
                            >
                              <X className="w-4 h-4" />
                            </button>
                          </div>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </div>

          {expiredInvites.length > 0 && (
            <p className="text-xs text-zinc-600 mt-2 flex items-center gap-1.5">
              <AlertCircle className="w-3 h-3" />
              {expiredInvites.length} expired invite{expiredInvites.length > 1 ? 's' : ''} hidden — these can be safely ignored or cleaned up in Firestore.
            </p>
          )}
        </div>
      )}

      {/* ── Info Footer ── */}
      <div className="bg-zinc-900/20 border border-zinc-800/80 rounded-xl p-4 flex items-start gap-3">
        <ShieldCheck className="w-4 h-4 text-zinc-400 flex-shrink-0 mt-0.5" />
        <p className="text-sm text-zinc-400">
          Role changes and invitations take effect immediately. SUPER_ADMIN is the only role that can manage invitations or remove admins.
          Invites are valid for <strong className="text-zinc-300">72 hours</strong>. When an invited user signs in with the matching Google account email, they are automatically provisioned into the admin team.
          All actions are recorded in Audit Logs.
        </p>
      </div>

      {/* ── Invite Modal ── */}
      {showInviteModal && canInvite && (
        <InviteModal
          onClose={() => setShowInviteModal(false)}
          onSend={handleSendInvite}
          existingEmails={blockedEmails}
        />
      )}
    </div>
  )
}

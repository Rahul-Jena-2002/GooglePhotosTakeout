import { useEffect, useRef, useState } from "react"
import { collection, query, orderBy, updateDoc, doc, addDoc, onSnapshot, getDoc, arrayUnion } from "firebase/firestore"
import { db } from "../../firebase"
import { useAuth } from "../../contexts/AuthContext"
import { useSearchParams } from "react-router-dom"
import { Search, AlertCircle, X, Mail, CheckCircle2, Clock, Inbox, Star } from "lucide-react"
import { useToastStore } from "../../store/useToastStore"
import { AdminPagination, SortableHeader, sortItems, useAdminSort } from "../../components/admin/AdminPagination"
import { Skeleton } from "../../components/ui/skeleton"

function getStatusBadgeClass(status: string): string {
  switch (status) {
    case 'OPEN':
      return 'bg-red-500/10 text-red-400 border border-red-500/20'
    case 'IN_PROGRESS':
      return 'bg-amber-500/10 text-amber-400 border border-amber-500/20'
    case 'RESOLVED':
      return 'bg-emerald-500/10 text-emerald-400 border border-emerald-500/20'
    default:
      return 'badge-closed border'
  }
}

export default function AdminSupport() {
  const { adminData } = useAuth()
  const [searchParams, setSearchParams] = useSearchParams()
  const [tickets, setTickets] = useState<any[]>([])
  const [queueStatus, setQueueStatus] = useState<'loading' | 'ready' | 'error'>('loading')
  const [queueAttempt, setQueueAttempt] = useState(0)
  const [filter, setFilter] = useState("all")
  const [typeFilter, setTypeFilter] = useState(() => searchParams.get("type") || "all")
  const [search, setSearch] = useState("")
  const [page, setPage] = useState(1)
  const pageSize = 5
  const { sort, onSort } = useAdminSort("createdAt", "desc")

  useEffect(() => {
    const qType = searchParams.get("type")
    if (qType) {
      setTypeFilter(qType)
    }
  }, [searchParams])
  
  // Drawer states
  const [selectedTicket, setSelectedTicket] = useState<any>(null)
  const [replyBody, setReplyBody] = useState("")
  const [sendingReply, setSendingReply] = useState(false)
  const [ticketActionError, setTicketActionError] = useState("")
  const [ticketUser, setTicketUser] = useState<any>(null)
  const [adminsList, setAdminsList] = useState<any[]>([])
  const ticketDialog = useRef<HTMLDialogElement>(null)
  const hasSelectedTicket = selectedTicket !== null

  useEffect(() => {
    const dialog = ticketDialog.current
    if (hasSelectedTicket && dialog && !dialog.open) dialog.showModal()
    if (!hasSelectedTicket && dialog?.open) dialog.close()
  }, [hasSelectedTicket])

  const handleTextareaKeyDown = (e: React.KeyboardEvent<HTMLTextAreaElement>, setVal: (s: string) => void) => {
    const isCtrl = e.ctrlKey || e.metaKey
    if (!isCtrl) return

    let wrapStart = ""
    let wrapEnd = ""

    if (e.key === "b" || e.key === "B") {
      wrapStart = "**"
      wrapEnd = "**"
    } else if (e.key === "i" || e.key === "I") {
      wrapStart = "*"
      wrapEnd = "*"
    } else if (e.key === "u" || e.key === "U") {
      wrapStart = "<u>"
      wrapEnd = "</u>"
    } else {
      return
    }

    e.preventDefault()
    const el = e.currentTarget
    const start = el.selectionStart ?? 0
    const end = el.selectionEnd ?? 0
    const selection = el.value.slice(start, end)
    const newValue = el.value.slice(0, start) + wrapStart + selection + wrapEnd + el.value.slice(end)

    setVal(newValue)
    setTimeout(() => {
      el.selectionStart = start + wrapStart.length
      el.selectionEnd = start + wrapStart.length + selection.length
      el.focus()
    }, 0)
  }


  useEffect(() => {
    let active = true
    let failed = false
    let ticketDocs: any[] | undefined
    let feedbackDocs: any[] | undefined

    const failQueue = () => {
      if (!active || failed) return
      failed = true
      setQueueStatus('error')
      setSelectedTicket(null)
    }

    const combine = () => {
      if (!active || failed || !ticketDocs || !feedbackDocs) return
      const merged = [...ticketDocs, ...feedbackDocs].sort((a, b) => (b.createdAt || 0) - (a.createdAt || 0))
      setTickets(merged)
      setQueueStatus('ready')
      
      // Keep selected ticket in sync in real time
      setSelectedTicket((prev: any) => {
        if (!prev) return null
        const found = merged.find(t => t.id === prev.id && t._collection === prev._collection)
        return found || null
      })
    }

    const qTickets = query(collection(db, "tickets"), orderBy("createdAt", "desc"))
    const unsubTickets = onSnapshot(qTickets, (snap) => {
      ticketDocs = snap.docs.map(d => ({
        ...d.data(),
        id: d.id,
        _collection: "tickets",
      }))
      combine()
    }, failQueue)

    const unsubFeedback = onSnapshot(collection(db, "feedback"), (snap) => {
      feedbackDocs = snap.docs.map(d => {
        const data = d.data()
        const createdAtMs = typeof data.createdAt === "number"
          ? data.createdAt
          : (data.createdAt?.toMillis ? data.createdAt.toMillis() : Date.now())
        return {
          ticketId: `FDB-${d.id.slice(0, 6).toUpperCase()}`,
          category: "feedback",
          type: "FEEDBACK",
          status: data.status || "OPEN",
          subject: `Feedback (${data.category || "General"})`,
          message: data.message || "",
          email: data.email || "anonymous",
          displayName: data.displayName || "Anonymous User",
          createdAt: createdAtMs,
          replies: data.replies || [],
          ...data,
          id: d.id,
          _collection: "feedback",
        }
      })
      combine()
    }, failQueue)

    // Load admin list for assignment dropdown
    const unsubAdmins = onSnapshot(collection(db, "admins"), (snap) => {
      setAdminsList(snap.docs.map(d => d.data()))
    }, () => {
      console.warn("Could not load the support assignee list.")
    })

    return () => {
      active = false
      unsubTickets()
      unsubFeedback()
      unsubAdmins()
    }
  }, [queueAttempt])

  const handleStatusChange = async (targetCol: "tickets" | "feedback", id: string, newStatus: string) => {
    try {
      await updateDoc(doc(db, targetCol, id), { status: newStatus })
    } catch {
      useToastStore.getState().addToast("Could not update the ticket status. Try again.", "error")
    }
  }

  const selectedOwnerUid = selectedTicket?.uid
  useEffect(() => {
    if (typeof selectedOwnerUid !== "string" || !/^[A-Za-z0-9_-]{1,128}$/.test(selectedOwnerUid) || selectedOwnerUid === "anonymous") return
    let current = true
    void getDoc(doc(db, "users", selectedOwnerUid)).then((snapshot) => {
      if (current) setTicketUser(snapshot.data() ?? null)
    }).catch(() => {
      if (current) console.warn("Could not load the ticket owner's profile.")
    })
    return () => { current = false }
  }, [selectedOwnerUid])

  const openTicketDetails = (ticket: any) => {
    if (ticket.uid !== selectedOwnerUid) setTicketUser(null)
    setSelectedTicket(ticket)
    setReplyBody("")
    setTicketActionError("")
  }

  const handleAssign = async (adminUid: string) => {
    if (!selectedTicket) return
    setTicketActionError("")
    try {
      const updates: any = { assignedTo: adminUid }
      // Auto-transition OPEN status to IN_PROGRESS on assignment
      if (selectedTicket.status === "OPEN" && adminUid) {
        updates.status = "IN_PROGRESS"
      }
      const targetCol = selectedTicket._collection === "feedback" ? "feedback" : "tickets"
      await updateDoc(doc(db, targetCol, selectedTicket.id), updates)
    } catch {
      setTicketActionError("Could not assign the ticket. Try again.")
    }
  }

  const handleClaimTicket = async () => {
    if (!selectedTicket || !adminData) return
    setTicketActionError("")
    try {
      const updates: any = { assignedTo: adminData.uid }
      // Auto-transition OPEN status to IN_PROGRESS on claim
      if (selectedTicket.status === "OPEN") {
        updates.status = "IN_PROGRESS"
      }
      const targetCol = selectedTicket._collection === "feedback" ? "feedback" : "tickets"
      await updateDoc(doc(db, targetCol, selectedTicket.id), updates)
      
      // Log activity
      await addDoc(collection(db, "admin_activity"), {
        actorUid: adminData.uid,
        actorName: adminData.displayName || "Support",
        actorRole: adminData.role || "SUPPORT",
        action: "TICKET_CLAIM",
        target: selectedTicket.id,
        description: selectedTicket._collection === "feedback" ? "Claimed feedback." : "Claimed support ticket.",
        timestamp: Date.now()
      }).catch(() => console.warn("Could not record the ticket claim activity."))
    } catch {
      setTicketActionError("Could not claim the ticket. Try again.")
    }
  }

  const handleReply = async () => {
    const message = replyBody.trim()
    if (!selectedTicket || !message || sendingReply) return
    setSendingReply(true)
    setTicketActionError("")
    try {
      const newReply = {
        sender: 'admin',
        message,
        timestamp: Date.now(),
        senderName: adminData?.displayName || "Support"
      }
      
      const targetCol = selectedTicket._collection === "feedback" ? "feedback" : "tickets"

      await updateDoc(doc(db, targetCol, selectedTicket.id), {
        status: "RESOLVED",
        adminReply: message,
        repliedAt: newReply.timestamp,
        repliedBy: adminData?.displayName || "Support",
        replies: arrayUnion(newReply)
      })

      // Log activity
      await addDoc(collection(db, "admin_activity"), {
        actorUid: adminData?.uid || "system",
        actorName: adminData?.displayName || "Support",
        actorRole: adminData?.role || "SUPPORT",
        action: selectedTicket._collection === "feedback" ? "FEEDBACK_REPLY" : "TICKET_REPLY",
        target: selectedTicket.id,
        description: selectedTicket._collection === "feedback" ? "Replied to feedback." : "Replied to and resolved support ticket.",
        timestamp: Date.now()
      }).catch(() => console.warn("Could not record the support reply activity."))

      setReplyBody("")
      useToastStore.getState().addToast("Reply sent and ticket resolved.", "success")
    } catch {
      setTicketActionError("Could not send the reply. Your draft is still here.")
    } finally {
      setSendingReply(false)
    }
  }

  const filteredTickets = tickets.filter(t => {
    const isFeedback = t.category === "feedback" || t.type === "FEEDBACK" || t.ticketId?.startsWith("FDB-")
    if (typeFilter === "feedback" && !isFeedback) return false
    if (typeFilter === "tickets" && isFeedback) return false
    if (filter !== "all" && t.status !== filter) return false
    if (search && !(t.email?.toLowerCase().includes(search.toLowerCase()) || t.subject?.toLowerCase().includes(search.toLowerCase()) || t.message?.toLowerCase().includes(search.toLowerCase()))) return false
    return true
  })

  // Reset pagination on filter or search changes
  useEffect(() => {
    setPage(1)
  }, [filter, search])

  const sortedTickets = sortItems(filteredTickets, sort, (item, key) => {
    if (key === "subject") return item.subject
    if (key === "email") return item.email
    if (key === "createdAt") return item.createdAt
    if (key === "status") return item.status
    return item[key]
  })

  const paginatedTickets = sortedTickets.slice((page - 1) * pageSize, page * pageSize)

  // Priority calculations
  const getTicketPriority = (plan: string) => {
    if (plan === "super") return { label: "High Priority", color: "bg-zinc-800 text-zinc-100 dark:bg-zinc-200 dark:text-zinc-900 border border-zinc-700 dark:border-zinc-300" }
    if (plan === "pro") return { label: "Medium Priority", color: "bg-zinc-900 text-zinc-300 dark:bg-zinc-850 dark:text-zinc-200 border border-zinc-800 dark:border-zinc-750" }
    if (plan === "recovery_pass") return { label: "Normal Priority", color: "bg-zinc-950/40 text-zinc-400 dark:bg-zinc-900/40 dark:text-zinc-400 border border-zinc-900 dark:border-zinc-800/80" }
    return { label: "Low Priority", color: "bg-transparent text-zinc-500 border border-zinc-900/40 dark:border-zinc-800/40" }
  }

  const activePriority = ticketUser ? getTicketPriority(ticketUser.plan || "free") : getTicketPriority("free")

  let tableRows: React.ReactNode = null
  if (queueStatus === 'loading') {
    tableRows = (
      <tr>
        <td colSpan={5} className="px-6 py-6">
          <p role="status" className="text-sm text-muted-foreground">Loading the support queue…</p>
          <div aria-hidden="true" className="mt-4 space-y-3">
            <Skeleton className="h-5 w-48 max-w-full" />
            <Skeleton className="h-5 w-36 max-w-full" />
          </div>
        </td>
      </tr>
    )
  } else if (queueStatus === 'error') {
    tableRows = (
      <tr>
        <td colSpan={5} className="px-6 py-6">
          <p role="alert" className="text-sm text-foreground">Could not load the support queue.</p>
          <button type="button" className="btn-monochrome-secondary mt-3 min-h-9 rounded-md px-3 text-sm" onClick={() => {
            setQueueStatus('loading')
            setQueueAttempt(attempt => attempt + 1)
          }}>Retry</button>
        </td>
      </tr>
    )
  } else if (filteredTickets.length === 0) {
    tableRows = (
      <tr>
        <td colSpan={5} className="px-6 py-8 text-center text-zinc-500">
          <AlertCircle className="w-8 h-8 text-zinc-700 mx-auto mb-2" />
          No tickets found in the queue.
        </td>
      </tr>
    )
  } else {
    tableRows = paginatedTickets.map((t) => (
      <tr 
        key={`${t._collection}/${t.id}`}
        onClick={() => openTicketDetails(t)}
        className="hover:bg-zinc-800/40 cursor-pointer transition-colors"
      >
        <td className="px-6 py-4">
          <div className="flex items-center gap-2 mb-0.5">
            <button type="button" aria-haspopup="dialog" onClick={(event) => { event.stopPropagation(); openTicketDetails(t) }} className="max-w-[240px] truncate text-left font-semibold text-zinc-200 underline-offset-4 hover:underline focus-visible:underline" title={t.subject}>
              {t.subject}
            </button>
            {(t.category === 'feedback' || t.ticketId?.startsWith('FDB-') || t.type === 'FEEDBACK') && (
              <span className="inline-flex items-center gap-1 px-1.5 py-0.5 rounded bg-amber-500/10 text-amber-400 border border-amber-500/20 text-[9px] font-bold flex-shrink-0">
                {Number.isInteger(t.rating) && t.rating >= 1 && t.rating <= 5 ? `Feedback · ${t.rating}/5` : 'Unrated feedback'}
              </span>
            )}
          </div>
          <div className="text-[10px] text-zinc-400 font-mono font-bold">{t.ticketId || `#${t.id.slice(0, 8)}`}</div>
        </td>
        <td className="px-6 py-4">
          <div className="text-zinc-300 font-medium">{t.email}</div>
        </td>
        <td className="px-6 py-4 text-zinc-400 text-xs">
          {new Date(t.createdAt).toLocaleString()}
        </td>
        <td className="px-6 py-4">
          <span className={`inline-flex items-center px-2 py-0.5 rounded text-[10px] font-bold uppercase tracking-wider ${getStatusBadgeClass(t.status)}`}>
            {t.status}
          </span>
        </td>
        <td className="px-6 py-4 text-right" onClick={(e) => e.stopPropagation()}>
          <select 
            value={t.status}
            onChange={(e) => handleStatusChange(t._collection, t.id, e.target.value)}
            className="bg-zinc-950 border border-zinc-800 rounded text-xs px-2.5 py-1 text-zinc-300 focus:outline-none cursor-pointer"
          >
            <option value="OPEN">Open</option>
            <option value="IN_PROGRESS">In Progress</option>
            <option value="RESOLVED">Resolve</option>
            <option value="CLOSED">Close</option>
          </select>
        </td>
      </tr>
    ))
  }

  return (
    <div className="relative font-sans text-zinc-100">
      
      {/* HEADER SECTION */}
      <div className="mb-8 flex flex-col md:flex-row md:items-end justify-between gap-4">
        <div>
          <h1 className="text-2xl font-bold tracking-tight text-white flex items-center gap-2">
            <Inbox className="w-6 h-6 text-zinc-400" /> Support Queue
          </h1>
          <p className="text-zinc-400 text-sm mt-1">Manage user support tickets, prioritize claims, and assign cases.</p>
        </div>
        
        <div className="flex flex-wrap items-center gap-3">
          {/* Type Filter Buttons */}
          <div className="flex bg-zinc-950 border border-zinc-800 rounded-lg p-0.5 text-xs font-semibold">
            <button
              onClick={() => { setTypeFilter("all"); setSearchParams({}); }}
              className={`px-3 py-1 rounded-md transition-all ${typeFilter === "all" ? "bg-zinc-800 text-white shadow-sm" : "text-zinc-400 hover:text-zinc-200"}`}
            >
              All Queue
            </button>
            <button
              onClick={() => { setTypeFilter("tickets"); setSearchParams({ type: "tickets" }); }}
              className={`px-3 py-1 rounded-md transition-all ${typeFilter === "tickets" ? "bg-zinc-800 text-white shadow-sm" : "text-zinc-400 hover:text-zinc-200"}`}
            >
              Support Tickets
            </button>
            <button
              onClick={() => { setTypeFilter("feedback"); setSearchParams({ type: "feedback" }); }}
              className={`px-3 py-1 rounded-md transition-all flex items-center gap-1.5 ${typeFilter === "feedback" ? "bg-indigo-600 text-white shadow-sm" : "text-zinc-400 hover:text-zinc-200"}`}
            >
              <Star className="w-3 h-3 fill-amber-400 text-amber-400" /> User Feedback
            </button>
          </div>

          <div className="relative">
            <Search className="w-4 h-4 text-zinc-500 absolute left-3 top-1/2 -translate-y-1/2" />
            <input 
              type="text" 
              placeholder="Search subject or email..." 
              value={search}
              onChange={(e) => setSearch(e.target.value)}
              className="bg-zinc-900 border border-zinc-800 rounded-md py-1.5 pl-9 pr-3 text-sm text-white focus:outline-none focus:border-zinc-500 w-56 focus:bg-zinc-950 transition-colors"
            />
          </div>
          <select 
            value={filter}
            onChange={(e) => setFilter(e.target.value)}
            className="bg-zinc-900 border border-zinc-800 rounded-md py-1.5 px-3 text-sm text-white focus:outline-none focus:border-zinc-500 cursor-pointer"
          >
            <option value="all">All Status</option>
            <option value="OPEN">Open</option>
            <option value="IN_PROGRESS">In Progress</option>
            <option value="RESOLVED">Resolved</option>
            <option value="CLOSED">Closed</option>
          </select>
        </div>
      </div>

      {/* TICKETS TABLE */}
      <div className="bg-zinc-900 border border-zinc-800 rounded-lg overflow-hidden shadow-xl">
        <div className="w-full overflow-x-auto">
          <table className="w-full text-left text-sm whitespace-nowrap">
            <thead className="bg-zinc-950/50 border-b border-zinc-800 text-zinc-400">
              <tr>
                <th className="px-6 py-3.5 font-medium">
                  <SortableHeader label="Ticket / Subject" sortKey="subject" sort={sort} onSort={onSort} />
                </th>
                <th className="px-6 py-3.5 font-medium">
                  <SortableHeader label="User Email" sortKey="email" sort={sort} onSort={onSort} />
                </th>
                <th className="px-6 py-3.5 font-medium">
                  <SortableHeader label="Created At" sortKey="createdAt" sort={sort} onSort={onSort} />
                </th>
                <th className="px-6 py-3.5 font-medium">
                  <SortableHeader label="Status" sortKey="status" sort={sort} onSort={onSort} />
                </th>
                <th className="px-6 py-3.5 font-medium text-right">Actions</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-zinc-800">
              {tableRows}
            </tbody>
          </table>
        </div>
        {queueStatus === 'ready' && <AdminPagination
          page={page}
          totalItems={sortedTickets.length}
          pageSize={pageSize}
          onPageChange={setPage}
        />}
      </div>

      <dialog
        ref={ticketDialog}
        aria-labelledby="admin-ticket-title"
        onClick={(event) => { if (event.target === event.currentTarget) event.currentTarget.close() }}
        onClose={() => { setSelectedTicket(null); setReplyBody("") }}
        className="fixed inset-y-0 left-auto right-0 m-0 h-dvh max-h-full w-full max-w-lg border-0 border-l border-zinc-800 bg-zinc-950 p-0 text-zinc-100 backdrop:bg-black/60"
      >
        {selectedTicket && (
          <div className="flex h-full flex-col">
            {/* Header */}
            <div className="p-6 border-b border-zinc-900 bg-zinc-950 flex justify-between items-center">
              <div>
                <h3 id="admin-ticket-title" className="text-base font-semibold text-zinc-100">
                  Ticket Details ({selectedTicket.ticketId || `#${selectedTicket.id.slice(0, 8)}`})
                </h3>
                <span className="font-mono text-[9px] text-zinc-500">Firestore Doc ID: {selectedTicket.id}</span>
              </div>
              <button
                type="button"
                aria-label="Close ticket details"
                onClick={() => ticketDialog.current?.close()}
                className="rounded-md p-2 text-zinc-300 hover:bg-zinc-900 focus-visible:outline focus-visible:outline-2"
              >
                <X aria-hidden="true" className="h-5 w-5" />
              </button>
            </div>

            {/* Scrollable details */}
            <div className="flex-grow p-6 overflow-y-auto space-y-6">
              {ticketActionError && <p role="alert" className="text-sm text-red-300">{ticketActionError}</p>}
              
              {/* Profile card & Priority */}
              <div className="p-4 bg-zinc-900/60 border border-zinc-800 rounded-xl space-y-3">
                <div className="flex justify-between items-start">
                  <div>
                    <h4 className="text-xs font-bold text-zinc-400 uppercase">Submitter</h4>
                    <div className="text-sm font-bold text-zinc-200 mt-0.5 flex items-center gap-1.5">
                      <Mail className="w-3.5 h-3.5 text-zinc-500" /> {selectedTicket.email}
                    </div>
                  </div>
                  <span className={`px-2 py-0.5 rounded text-[10px] font-bold uppercase border ${activePriority.color}`}>
                    {activePriority.label}
                  </span>
                </div>
                
                {ticketUser && (
                  <div className="grid grid-cols-2 gap-2 pt-2 border-t border-zinc-800/80 text-[10px] text-zinc-500">
                    <div>User Plan: <span className="text-zinc-300 font-bold uppercase">{ticketUser.plan || "free"}</span></div>
                    <div>Files Restored: <span className="text-zinc-300 font-bold">{(ticketUser.totalFilesProcessed || 0).toLocaleString()}</span></div>
                    {ticketUser.username && (
                      <div className="col-span-2">Username: <span className="text-zinc-300 font-semibold font-mono">@{ticketUser.username}</span></div>
                    )}
                    {(ticketUser.firstName || ticketUser.lastName) && (
                      <div className="col-span-2">Name: <span className="text-zinc-300 font-semibold">{ticketUser.firstName} {ticketUser.lastName}</span></div>
                    )}
                  </div>
                )}
              </div>

              {/* Message Details */}
              <div className="space-y-2">
                <h4 className="text-xs font-bold text-zinc-400 uppercase">Subject & Description</h4>
                {Number.isInteger(selectedTicket.rating) && selectedTicket.rating >= 1 && selectedTicket.rating <= 5 && (
                  <div className="flex items-center gap-2 p-2.5 rounded-xl bg-amber-500/10 border border-amber-500/20 text-xs font-semibold text-amber-300">
                    <div className="flex items-center gap-0.5">
                      {[1, 2, 3, 4, 5].map((s) => (
                        <Star key={s} className={`w-3.5 h-3.5 ${s <= selectedTicket.rating ? 'fill-amber-400 text-amber-400' : 'text-zinc-600'}`} />
                      ))}
                    </div>
                    <span>Rating: {selectedTicket.rating}/5</span>
                    {selectedTicket.category && (
                      <span className="ml-auto px-2 py-0.5 rounded bg-zinc-900 border border-zinc-800 text-[10px] text-zinc-400 capitalize">
                        {selectedTicket.category}
                      </span>
                    )}
                  </div>
                )}
                <div className="bg-zinc-950 border border-zinc-900 p-4 rounded-xl">
                  <div className="font-bold text-white text-sm mb-2 leading-snug">{selectedTicket.subject}</div>
                  <p className="text-xs text-zinc-300 leading-relaxed whitespace-pre-wrap font-sans italic">
                    "{selectedTicket.message || "No description provided."}"
                  </p>
                  <div className="text-[10px] text-zinc-500 mt-4 flex items-center gap-1.5">
                    <Clock className="w-3.5 h-3.5 text-zinc-600" /> Raised at: {new Date(selectedTicket.createdAt).toLocaleString()}
                  </div>
                </div>
              </div>

              {/* Support Team Assignee */}
              <div className="space-y-2">
                <h4 className="text-xs font-bold text-zinc-400 uppercase">Assigned Agent</h4>
                <div className="flex gap-2">
                  <div className="relative flex-grow">
                    <select
                      value={selectedTicket.assignedTo || ""}
                      onChange={(e) => handleAssign(e.target.value)}
                      className="w-full bg-zinc-950 border border-zinc-800 rounded-lg p-2.5 text-xs text-zinc-300 focus:outline-none cursor-pointer"
                    >
                      <option value="">-- Unassigned --</option>
                      {adminsList
                        .filter(a => ["SUPER_ADMIN", "ADMIN", "SUPPORT"].includes(a.role))
                        .map(a => (
                          <option key={a.uid} value={a.uid}>{a.displayName} ({a.role.replace("_", " ")})</option>
                        ))
                      }
                    </select>
                  </div>
                  {(!selectedTicket.assignedTo || selectedTicket.assignedTo !== adminData?.uid) && adminData && (
                    <button
                      onClick={handleClaimTicket}
                      className="px-3.5 bg-zinc-950 hover:bg-black dark:bg-white dark:hover:bg-zinc-100 text-zinc-100 dark:text-zinc-950 border border-zinc-950 dark:border-white text-xs font-bold rounded-lg transition-all"
                    >
                      Claim
                    </button>
                  )}
                </div>
              </div>

              {/* Conversation History / Thread */}
              {((selectedTicket.adminReply && (!selectedTicket.replies || selectedTicket.replies.length === 0)) || (selectedTicket.replies && selectedTicket.replies.length > 0)) && (
                <div className="space-y-3 pt-4 border-t border-zinc-900">
                  <h4 className="text-xs font-bold text-zinc-400 uppercase">Conversation History</h4>
                  <div className="space-y-3 max-h-60 overflow-y-auto pr-1">
                    {selectedTicket.adminReply && (!selectedTicket.replies || selectedTicket.replies.length === 0) && (
                      <div className="bg-zinc-900/20 border border-zinc-800/80 p-3.5 rounded-xl ml-6">
                        <div className="text-[10px] font-bold text-zinc-400 uppercase mb-1">Developer Reply Sent (Legacy)</div>
                        <p className="text-xs text-zinc-300 leading-relaxed font-sans">{selectedTicket.adminReply}</p>
                        <div className="text-[9px] text-zinc-500 mt-2 font-mono">Replied by {selectedTicket.repliedBy || "Support"}</div>
                      </div>
                    )}

                    {selectedTicket.replies?.map((reply: any, rIdx: number) => {
                      const isUserReply = reply.sender === 'user'
                      return (
                        <div 
                          key={`reply-${reply.timestamp || rIdx}`} 
                          className={`p-3.5 rounded-xl ${
                            isUserReply 
                              ? 'bg-zinc-900 border border-zinc-800/80 mr-6' 
                              : 'bg-zinc-900/20 border border-zinc-800/80 ml-6'
                          }`}
                        >
                          <div className={`text-[10px] font-bold uppercase mb-1 ${isUserReply ? 'text-zinc-500' : 'text-zinc-450 dark:text-zinc-400'}`}>
                            {isUserReply ? `${reply.senderName || 'User'} (User)` : `${reply.senderName || 'Support'} (Support)`}
                          </div>
                          <p className="text-xs text-zinc-300 leading-relaxed font-sans whitespace-pre-wrap">{reply.message}</p>
                          <div className="text-[9px] text-zinc-500 mt-2 font-mono">
                            {new Date(reply.timestamp).toLocaleString()}
                          </div>
                        </div>
                      )
                    })}
                  </div>
                </div>
              )}

              {/* Developer Response Area */}
              <div className="space-y-2 pt-4 border-t border-zinc-900">
                <div className="flex items-center justify-between">
                  <h4 className="text-xs font-bold text-zinc-400 uppercase">Support reply</h4>
                  <span className="text-[9px] text-zinc-500 font-mono select-none">
                    Ctrl+B = <strong>bold</strong> | Ctrl+I = <em>italic</em> | Ctrl+U = <u>underline</u>
                  </span>
                </div>
                
                {selectedTicket.status === 'CLOSED' ? (
                  <div className="p-4 bg-zinc-900/40 border border-zinc-800 rounded-xl text-center text-xs text-zinc-500 font-bold uppercase tracking-wider">
                    Ticket closed. No further replies can be sent.
                  </div>
                ) : (
                  <div className="space-y-3">
                    <textarea
                      aria-label="Support reply"
                      placeholder="Write a reply"
                      value={replyBody}
                      disabled={sendingReply}
                      onChange={(e) => setReplyBody(e.target.value)}
                      onKeyDown={(e) => handleTextareaKeyDown(e, setReplyBody)}
                      rows={5}
                      className="w-full resize-none rounded-xl border border-zinc-800 bg-zinc-950 p-3 text-sm leading-relaxed text-white focus:border-zinc-500"
                    />
                    <button
                      onClick={handleReply}
                      disabled={sendingReply || !replyBody.trim()}
                      className="w-full h-10 bg-zinc-950 hover:bg-black dark:bg-white dark:hover:bg-zinc-100 text-zinc-100 dark:text-zinc-950 border border-zinc-950 dark:border-white disabled:opacity-50 font-bold rounded-lg shadow-sm text-xs transition-all flex items-center justify-center gap-2"
                    >
                      <CheckCircle2 aria-hidden="true" className="w-4 h-4" /> {sendingReply ? "Sending reply…" : "Send Reply & Resolve Ticket"}
                    </button>
                  </div>
                )}
              </div>

            </div>
          </div>
        )}
      </dialog>

    </div>
  )
}

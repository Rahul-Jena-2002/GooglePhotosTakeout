import { useEffect, useRef, useState } from "react"
import { collection, query, orderBy, getDocsFromServer, updateDoc, doc, deleteDoc } from "firebase/firestore"
import { db } from "../../firebase"
import { Check, X, Send, Trash2, Star } from "lucide-react"
import AdminLoading from "../../components/admin/layout/AdminLoading"

export default function AdminReviews() {
  const [reviews, setReviews] = useState<any[]>([])
  const [loading, setLoading] = useState(true)
  const [loadFailed, setLoadFailed] = useState(false)
  const [error, setError] = useState("")
  const [replyText, setReplyText] = useState<{ [key: string]: string }>({})
  const loadRevision = useRef(0)

  const handleToggleFeatured = async (id: string, featured: boolean) => {
    try {
      await updateDoc(doc(db, "reviews", id), { featured })
      fetchReviews()
    } catch {
      setError("Could not update the review. Please try again.")
    }
  }

  useEffect(() => {
    void fetchReviews()
    return () => { loadRevision.current++ }
  }, [])

  const fetchReviews = async () => {
    const revision = ++loadRevision.current
    setLoading(true)
    setLoadFailed(false)
    setError("")
    try {
      const q = query(collection(db, "reviews"), orderBy("createdAt", "desc"))
      const snap = await getDocsFromServer(q)
      if (revision === loadRevision.current) setReviews(snap.docs.map(d => ({ ...d.data(), id: d.id })))
    } catch {
      if (revision === loadRevision.current) {
        setReviews([])
        setLoadFailed(true)
      }
    } finally {
      if (revision === loadRevision.current) setLoading(false)
    }
  }

  const handleStatusChange = async (id: string, newStatus: string) => {
    try {
      await updateDoc(doc(db, "reviews", id), { status: newStatus })
      fetchReviews()
    } catch {
      setError("Could not update the review. Please try again.")
    }
  }

  const handleReplySubmit = async (id: string) => {
    const text = replyText[id]?.trim()
    if (!text) return
    try {
      await updateDoc(doc(db, "reviews", id), { adminReply: text })
      setReplyText(current => ({ ...current, [id]: "" }))
      fetchReviews()
    } catch {
      setError("Could not send the reply. Please try again.")
    }
  }

  const handleDelete = async (id: string) => {
    if (!window.confirm("Are you sure you want to permanently delete this review?")) return
    try {
      await deleteDoc(doc(db, "reviews", id))
      fetchReviews()
    } catch {
      setError("Could not delete the review. Please try again.")
    }
  }

  return (
    <div>
      <div className="mb-8">
        <h1 className="text-2xl font-bold tracking-tight text-foreground">Review Moderation</h1>
        <p className="text-sm text-muted-foreground">Approve community reviews and post developer replies.</p>
      </div>

      <div className="space-y-6">
        {error && <p role="alert" className="text-sm text-red-700 dark:text-red-300">{error}</p>}
        {loading ? (
          <AdminLoading message="Loading reviews…" />
        ) : loadFailed ? (
          <div className="space-y-3 rounded-lg border border-border bg-card p-6">
            <p role="alert" className="text-sm text-foreground">Could not load reviews.</p>
            <button type="button" onClick={() => void fetchReviews()} className="rounded-md border border-border px-3 py-2 text-sm font-medium text-foreground hover:bg-muted">
              Retry
            </button>
          </div>
        ) : reviews.length === 0 ? (
          <div className="rounded-lg border border-border bg-card px-6 py-12 text-center text-sm text-muted-foreground">
            No reviews have been submitted yet.
          </div>
        ) : (
          reviews.map((r) => (
            <div key={r.id} className="rounded-lg border border-border bg-card p-4 sm:p-6">
              <div className="mb-4 flex flex-wrap items-start justify-between gap-3">
                <div className="flex min-w-0 items-center gap-3">
                  <div aria-hidden="true" className="flex size-10 shrink-0 items-center justify-center rounded-full bg-muted text-lg font-bold text-foreground">
                    {r.displayName?.charAt(0) || "U"}
                  </div>
                  <div className="min-w-0">
                    <div className="flex flex-wrap items-center gap-2 break-all font-bold text-foreground">
                      {r.displayName || "Anonymous User"}
                      <span className="rounded bg-muted px-2 py-0.5 text-xs font-semibold text-foreground">
                        {r.status || 'PENDING'}
                      </span>
                    </div>
                    <div className="text-xs text-muted-foreground">
                      {r.createdAt?.seconds ? new Date(r.createdAt.seconds * 1000).toLocaleString() : 'Unknown Date'}
                    </div>
                  </div>
                </div>

                <div className="flex gap-2">
                  {r.status === 'APPROVED' && (
                    <button 
                      onClick={() => handleToggleFeatured(r.id, !r.featured)} 
                      className="rounded-md border border-border p-2 text-foreground hover:bg-muted"
                      title={r.featured ? "Remove from Homepage" : "Feature on Homepage"}
                    >
                      <Star className={`w-4 h-4 ${r.featured ? 'fill-current' : ''}`} />
                    </button>
                  )}
                  {r.status !== 'APPROVED' && (
                    <button onClick={() => handleStatusChange(r.id, 'APPROVED')} className="rounded-md p-2 text-emerald-700 hover:bg-muted dark:text-emerald-300" title="Approve">
                      <Check className="w-4 h-4" />
                    </button>
                  )}
                  {r.status !== 'REJECTED' && (
                    <button onClick={() => handleStatusChange(r.id, 'REJECTED')} className="rounded-md p-2 text-foreground hover:bg-muted" title="Reject">
                      <X className="w-4 h-4" />
                    </button>
                  )}
                  <button onClick={() => handleDelete(r.id)} className="rounded-md p-2 text-red-700 hover:bg-muted dark:text-red-300" title="Delete permanently">
                    <Trash2 className="w-4 h-4" />
                  </button>
                </div>
              </div>

              <div className="mb-4">
                {Number.isInteger(r.rating) && r.rating >= 1 && r.rating <= 5 && (
                  <p className="mb-2 text-sm text-muted-foreground">Rating {r.rating} of 5</p>
                )}
                <p className="break-words text-foreground">{r.message}</p>
              </div>

              {/* Developer Reply Section */}
              <div className="mt-4 border-t border-border pt-4">
                {r.adminReply ? (
                  <div className="rounded-md bg-muted p-4">
                    <div className="mb-1 text-xs font-semibold text-muted-foreground">Your reply</div>
                    <p className="break-words text-sm text-foreground">{r.adminReply}</p>
                  </div>
                ) : (
                  <div className="flex gap-2">
                    <input 
                      type="text" 
                      aria-label="Public developer reply"
                      placeholder="Write a public developer reply..."
                      value={replyText[r.id] || ""}
                      onChange={(e) => setReplyText({...replyText, [r.id]: e.target.value})}
                      className="min-w-0 flex-1 rounded-md border border-border bg-background px-3 py-2 text-sm text-foreground focus-visible:outline focus-visible:outline-ring"
                    />
                    <button 
                      onClick={() => handleReplySubmit(r.id)}
                      disabled={!replyText[r.id]?.trim()}
                      className="flex items-center gap-2 rounded-md bg-primary px-4 py-2 text-sm font-medium text-primary-foreground hover:bg-primary/90 disabled:opacity-50"
                    >
                      <Send className="w-4 h-4" /> Reply
                    </button>
                  </div>
                )}
              </div>

            </div>
          ))
        )}
      </div>
    </div>
  )
}

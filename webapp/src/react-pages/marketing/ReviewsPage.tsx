import { useEffect, useRef, useState } from "react"
import { useAuth, AuthProvider } from "../../contexts/AuthContext"
import { Button } from "../../components/ui/button"
import { Skeleton } from "../../components/ui/skeleton"
import { RatingField } from "../../components/ui/RatingField"
import { collection, doc, query, where, getDocs, setDoc, serverTimestamp } from "firebase/firestore"
import { FirebaseError } from "firebase/app"
import { db } from "../../firebase"

type PublicReview = {
  id: string
  message: string
  displayName: string
  rating: number | null
  createdAtSeconds: number
  adminReply: string
}

export function ReviewsLoading() {
  return (
    <div className="min-h-44">
      <p role="status" className="mb-4 text-sm text-zinc-600 dark:text-zinc-400">Loading community reviews…</p>
      <div aria-hidden="true" className="max-w-3xl divide-y divide-border border-y border-border">
        {[0, 1].map((index) => (
          <div key={index} className="space-y-4 py-5">
            <Skeleton className="h-4 w-24" />
            <Skeleton className="h-4 w-full" />
            <Skeleton className="h-4 w-2/3" />
            <Skeleton className="h-5 w-32" />
          </div>
        ))}
      </div>
    </div>
  )
}

function ReviewsPageContent() {
  const { user } = useAuth()
  const [reviews, setReviews] = useState<PublicReview[]>([])
  const [loading, setLoading] = useState(true)
  const [loadError, setLoadError] = useState(false)
  const [submitError, setSubmitError] = useState("")
  
  // Submission Form State
  const [showForm, setShowForm] = useState(false)
  const [rating, setRating] = useState(0)
  const [message, setMessage] = useState("")
  const [submitting, setSubmitting] = useState(false)
  const [submitSuccess, setSubmitSuccess] = useState(false)

  const writeReviewButton = useRef<HTMLButtonElement>(null)
  const formHeading = useRef<HTMLHeadingElement>(null)
  const restoreTriggerFocus = useRef(false)

  useEffect(() => {
    if (showForm) {
      formHeading.current?.focus()
    } else if (restoreTriggerFocus.current) {
      restoreTriggerFocus.current = false
      writeReviewButton.current?.focus()
    }
  }, [showForm])

  const handleWriteReviewClick = () => {
    setSubmitError("")
    setShowForm(true)
  }

  useEffect(() => {
    fetchReviews()
  }, [])

  const fetchReviews = async () => {
    setLoading(true)
    setLoadError(false)
    try {
      const q = query(
        collection(db, "reviews"),
        where("status", "==", "APPROVED")
      )
      const snap = await getDocs(q)
      const allApproved: PublicReview[] = []
      for (const review of snap.docs) {
        const { message, displayName, rating, createdAt, adminReply } = review.data()
        if (typeof message !== "string" || !message.trim()) continue
        allApproved.push({
          id: review.id,
          message,
          displayName: typeof displayName === "string" ? displayName.trim() : "",
          rating: typeof rating === "number" && Number.isInteger(rating) && rating >= 1 && rating <= 5 ? rating : null,
          createdAtSeconds: Number.isFinite(createdAt?.seconds) ? createdAt.seconds : 0,
          adminReply: typeof adminReply === "string" ? adminReply.trim() : "",
        })
      }
      // Sort in memory to avoid requiring a Firestore composite index
      allApproved.sort((a, b) => b.createdAtSeconds - a.createdAtSeconds)
      setReviews(allApproved)
    } catch {
      console.warn("Could not load community reviews.")
      setLoadError(true)
    } finally {
      setLoading(false)
    }
  }

  const handleSubmitReview = async (e: React.FormEvent) => {
    e.preventDefault()
    if (!user || !rating || !message.trim() || submitting) return

    const name = (user.displayName || "Anonymous").slice(0, 100)
    setSubmitting(true)
    setSubmitError("")
    try {
      await setDoc(doc(db, "reviews", user.uid), {
        uid: user.uid,
        displayName: name,
        photoURL: null,
        rating,
        message: message.trim(),
        status: "PENDING",
        createdAt: serverTimestamp()
      })
      setSubmitSuccess(true)
      setShowForm(false)
      setMessage("")
      setRating(0)
    } catch (err) {
      setSubmitError(err instanceof FirebaseError && err.code === "permission-denied"
        ? "This account may already have a review. Contact support if you need help updating it."
        : "Your review could not be sent. Please check your connection and try again.")
    } finally {
      setSubmitting(false)
    }
  }

  return (
    <div>
      {!showForm && <div className="mb-8">

        {/* Review Action */}
        {!showForm && !submitSuccess && (
          <div>
            {user ? <Button
              ref={writeReviewButton}
              onClick={handleWriteReviewClick}
              size="lg" 
              className="btn-monochrome-primary rounded-lg px-5 font-semibold"
            >
              Write a review
            </Button> : <a href="/login" className="btn-monochrome-primary inline-flex min-h-11 items-center rounded-lg px-5 font-semibold">Sign in to write a review</a>}
          </div>
        )}

        {submitSuccess && (
          <p role="status"
            className="inline-block rounded-lg border border-emerald-500/20 bg-emerald-500/10 px-4 py-3 text-sm font-medium text-emerald-700 dark:text-emerald-400"
          >
            Your review was submitted for moderation.
          </p>
        )}
      </div>}

      {/* SUBMISSION FORM */}
      {showForm && (
        <div className="relative z-10 mb-10 max-w-2xl">
            <form onSubmit={handleSubmitReview} className="rounded-lg border border-zinc-200 bg-zinc-50 p-6 text-left dark:border-zinc-800 dark:bg-zinc-900">
              <h2 ref={formHeading} tabIndex={-1} className="mb-6 text-xl font-bold text-foreground">Write your review</h2>

              <div className="mb-6">
                <RatingField label="Choose a rating" rating={rating} onChange={setRating} />
              </div>

              <div className="mb-6">
                <label htmlFor="review-message" className="block text-sm font-medium text-zinc-700 dark:text-zinc-300 mb-2">Message</label>
                <p id="review-visibility" className="mb-2 text-sm text-zinc-600 dark:text-zinc-400">Each account has one review. Approved reviews display your account name and message publicly.</p>
                <textarea
                  id="review-message"
                  aria-describedby="review-visibility"
                  required
                  maxLength={2000}
                  rows={4}
                  value={message}
                  onChange={(e) => setMessage(e.target.value)}
                  placeholder="How was your experience using TakeoutFix?"
                  className="w-full resize-y rounded-md border border-input bg-background p-3 text-foreground focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2"
                ></textarea>
              </div>

              {submitError && <p role="alert" className="mb-4 text-sm text-red-600 dark:text-red-400">{submitError}</p>}
              {!user && <p className="mb-4 text-sm text-zinc-600 dark:text-zinc-400"><a className="underline" href="/login">Sign in</a> to submit your review.</p>}

              <div className="flex justify-end gap-3">
                <Button type="button" variant="ghost" onClick={() => {
                  restoreTriggerFocus.current = true
                  setShowForm(false)
                }}>Cancel</Button>
                <Button type="submit" disabled={!user || !rating || submitting || !message.trim()} className="btn-monochrome-primary">
                  {submitting ? "Submitting…" : "Submit review"}
                </Button>
              </div>
            </form>
        </div>
      )}

      {loading ? (
        <ReviewsLoading />
      ) : loadError ? (
        <div className="min-h-44 rounded-lg border border-zinc-200 p-5 dark:border-zinc-800">
          <p role="alert" className="mb-4 text-zinc-600 dark:text-zinc-400">Reviews could not be loaded.</p>
          <Button type="button" variant="outline" onClick={fetchReviews}>Try again</Button>
        </div>
      ) : reviews.length === 0 ? (
        <div className="rounded-lg border border-zinc-200 p-5 dark:border-zinc-800">
          <p role="status" className="text-sm text-zinc-600 dark:text-zinc-400">No reviews have been published yet.</p>
        </div>
      ) : (
        <ol role="list" aria-label="Published reviews" className="max-w-3xl divide-y divide-border border-y border-border">
          {reviews.map(review => (
            <li key={review.id} className="min-w-0 space-y-3 py-5">
              <figure className="space-y-3">
                <figcaption className="flex flex-wrap items-baseline gap-x-3 gap-y-1 text-sm">
                  <span className="min-w-0 break-words font-medium text-foreground">{review.displayName || "Anonymous"}</span>
                  {review.createdAtSeconds > 0 && (
                    <span className="text-muted-foreground">{new Date(review.createdAtSeconds * 1000).toLocaleDateString()}</span>
                  )}
                  {review.rating !== null && (
                    <span className="text-muted-foreground">{review.rating} out of 5 stars</span>
                  )}
                </figcaption>
                <blockquote className="whitespace-pre-wrap break-words text-sm leading-relaxed text-foreground">{review.message}</blockquote>
              </figure>
              {review.adminReply && (
                <div className="rounded-md bg-muted p-3 text-sm leading-relaxed">
                  <p className="mb-1 font-medium text-foreground">Developer reply</p>
                  <p className="whitespace-pre-wrap break-words text-muted-foreground">{review.adminReply}</p>
                </div>
              )}
            </li>
          ))}
        </ol>
      )}
    </div>
  )
}

export default function ReviewsPage() {
  return (
    <AuthProvider>
      <ReviewsPageContent />
    </AuthProvider>
  )
}

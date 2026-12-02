import { useState, useEffect } from "react"
import { useAuth, AuthProvider } from "../../contexts/AuthContext"
import { Card, CardContent } from "../../components/ui/card"
import { Button } from "../../components/ui/button"
import { Input } from "../../components/ui/input"
import { Textarea } from "../../components/ui/textarea"
import { RatingField } from "../../components/ui/RatingField"
import { collection, query, where, getDocs, addDoc, doc, updateDoc, onSnapshot, arrayUnion } from "firebase/firestore"
import { db } from "../../firebase"
import { Skeleton } from "../../components/ui/skeleton"
import { ToastContainer } from "../../components/ui/toast"
import { notifyAdminsOnTicketRaised, notifyAdminsOnTicketReply } from "../../lib/ticketNotify"

interface SupportFaq {
  id: string;
  tag: string;
  q: string;
  a: string;
}

const DEFAULT_SUPPORT_FAQS: SupportFaq[] = [
  { id: "offline-work",    tag: "Privacy",  q: "Are my photos uploaded?", a: "The browser restore tool processes selected photos and videos on your device. The website uses separate online services for accounts, support, diagnostics, and advertising. See the Privacy Policy for details." },
  { id: "out-of-order",    tag: "Metadata", q: "Why do some photos show the wrong date after Google Takeout?", a: "A photo app may show the date a file was copied, or ignore extra details stored in a separate JSON file. TakeoutFix can add available dates to supported files. Try a few copies first and check them in your photo app." },
  { id: "metadata-types",  tag: "Metadata", q: "What information can be restored?", a: "TakeoutFix can add available dates and, for supported files, locations from matching details files. Results depend on the file type and the information in your download. Missing information cannot be invented." },
  { id: "free-limit", tag: "Getting started", q: "Is TakeoutFix free to use?", a: "Yes. In the browser, guests can process up to 100 files. Sign in for free to remove that guest limit. Your device and browser still have practical limits, so check your results and keep your original download." },
  { id: "video-support",   tag: "Formats",  q: "Does it support videos?",                                                                       a: "Yes! We support .mp4 and .mov files alongside standard image formats like .jpg, .heic, and .png." },
  { id: "no-install",      tag: "About",    q: "Can I fix Google Takeout metadata online without downloading any software?",                     a: "Yes. The browser-based tool does not require a separate installation and processes selected media locally on your device. An internet connection is needed to load the site and optional online features." }
];

const SUPPORT_SECTIONS = [
  { id: 'faq', label: 'Common questions' },
  { id: 'new', label: 'Open a ticket' },
  { id: 'tickets', label: 'My tickets' },
  { id: 'feedback', label: 'Give feedback' },
] as const;

// Renders **bold**, *italic*, and <u>underline</u> markers as JSX elements
function renderBoldText(text: string) {
  if (!text) return "";
  const regex = /(\*\*.*?\*\*|\*.*?\*|<u>.*?<\/u>)/g;
  const parts = text.split(regex);
  return parts.map((part, index) => {
    if (part.startsWith('**') && part.endsWith('**')) {
      return <strong key={index} className="font-bold">{part.slice(2, -2)}</strong>;
    }
    if (part.startsWith('*') && part.endsWith('*')) {
      return <em key={index} className="italic">{part.slice(1, -1)}</em>;
    }
    if (part.startsWith('<u>') && part.endsWith('</u>')) {
      return <u key={index}>{part.slice(3, -4)}</u>;
    }
    return part;
  });
}

function SupportPageContent({ user, userData }: Pick<ReturnType<typeof useAuth>, 'user' | 'userData'>) {
  const [activeTab, setActiveTab] = useState(() => {
    if (typeof window !== 'undefined') {
      const params = new URLSearchParams(window.location.search);
      const tab = params.get("tab");
      return tab === "new" || tab === "tickets" || tab === "feedback" ? tab : "faq";
    }
    return "faq";
  })
  
  const [tickets, setTickets] = useState<any[]>([])
  const [loading, setLoading] = useState(true)
  const [ticketsLoadError, setTicketsLoadError] = useState(false)
  const [submitStatus, setSubmitStatus] = useState<"idle" | "submitting" | "success" | "error">("idle")
  
  const [newTicket, setNewTicket] = useState({ subject: "", message: "", name: "", email: "" })

  // Feedback Form State
  const [feedbackRating, setFeedbackRating] = useState(0)
  const [feedbackCategory, setFeedbackCategory] = useState("general")
  const [feedbackMessage, setFeedbackMessage] = useState("")
  const [feedbackSubmitStatus, setFeedbackSubmitStatus] = useState<"idle" | "submitting" | "success" | "error" | "limited">("idle")

  const [expandedTicketId, setExpandedTicketId] = useState<string | null>(null)
  const [followUpText, setFollowUpText] = useState("")
  const [ticketActionError, setTicketActionError] = useState("")
  const [faqItems, setFaqItems] = useState<SupportFaq[]>(DEFAULT_SUPPORT_FAQS)

  // Load FAQs from Firestore (same doc the admin saves to)
  useEffect(() => {
    if (activeTab !== "faq") return;
    const unsub = onSnapshot(doc(db, "settings", "faqs"), (snap) => {
      if (snap.exists()) {
        const data = snap.data();
        if (Array.isArray(data.items) && data.items.length > 0) {
          // Admin saves {id, question, answer, tag} — map to {id, q, a, tag}
          setFaqItems(data.items.map((item: any) => ({
            id:  item.id  || String(Math.random()),
            tag: item.tag || "General",
            q:   item.question || item.q || "",
            a:   item.answer   || item.a || "",
          })));
        }
      }
    }, () => { /* keep defaults on error */ });
    return () => unsub();
  }, [activeTab]);

  const toggleTicketExpand = (id: string) => {
    setExpandedTicketId(expandedTicketId === id ? null : id)
    setFollowUpText("")
    setTicketActionError("")
  }

  const handleFollowUp = async (ticketId: string) => {
    if (!followUpText.trim()) return
    setTicketActionError("")
    try {
      const newReply = {
        sender: 'user',
        message: followUpText.trim(),
        timestamp: Date.now(),
        senderName: (userData?.firstName || user?.displayName?.split(" ")[0] || "User").slice(0, 100)
      }
      
      const ticketRef = doc(db, "tickets", ticketId)
      await updateDoc(ticketRef, {
        status: "IN_PROGRESS",
        replies: arrayUnion(newReply)
      })

      // Dispatch real-time in-app notification to all team members
      notifyAdminsOnTicketReply({
        ticketId,
        userEmail: user?.email || "Unknown",
        userName: newReply.senderName,
        replyMessage: newReply.message,
      }).catch(() => console.warn("Could not notify support about the reply."))
      
      setFollowUpText("")
      loadTickets()
    } catch {
      console.warn("Could not send the ticket reply.")
      setTicketActionError("Your reply could not be sent. Please email takeoutfix.support@gmail.com and include your ticket number.")
    }
  }

  const handleCloseTicket = async (ticketId: string) => {
    setTicketActionError("")
    try {
      const ticketRef = doc(db, "tickets", ticketId)
      await updateDoc(ticketRef, {
        status: "CLOSED"
      })
      loadTickets()
    } catch {
      console.warn("Could not close the ticket.")
      setTicketActionError("Your ticket could not be closed. Please try again or email takeoutfix.support@gmail.com.")
    }
  }

  useEffect(() => {
    if (typeof window !== 'undefined') {
      const url = new URL(window.location.href);
      url.searchParams.set("tab", activeTab);
      window.history.replaceState({}, "", url.toString());
    }
    if (activeTab === "tickets" && user) {
      loadTickets()
    }
  }, [activeTab, user])

  const loadTickets = async () => {
    setLoading(true)
    setTicketsLoadError(false)
    try {
      const q = query(
        collection(db, "tickets"), 
        where("uid", "==", user?.uid)
      )
      const snap = await getDocs(q)
      const ticketList = snap.docs.map(d => ({ id: d.id, ...d.data() }))
      ticketList.sort((a: any, b: any) => b.createdAt - a.createdAt)
      setTickets(ticketList)
    } catch {
      console.warn("Could not load support tickets.")
      setTicketsLoadError(true)
    }
    setLoading(false)
  }

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault()
    if (!newTicket.subject.trim() || !newTicket.message.trim()) return
    if (!user) {
      setSubmitStatus("error")
      return
    }

    setSubmitStatus("submitting")
    const ticketId = 'TKT-' + Math.floor(100000 + Math.random() * 900000)
    const submitterName = user?.displayName || newTicket.name.trim() || "Anonymous"
    const submitterEmail = user.email || "anonymous"
    try {
      const docRef = await addDoc(collection(db, "tickets"), {
        ticketId,
        uid: user.uid,
        email: submitterEmail,
        name: submitterName,
        subject: newTicket.subject,
        message: newTicket.message,
        status: "OPEN",
        createdAt: Date.now(),
        replies: []
      })
      setSubmitStatus("success")

      notifyAdminsOnTicketRaised({
        ticketId,
        userEmail: submitterEmail,
        userName: submitterName,
        subject: newTicket.subject,
        message: newTicket.message,
        ticketDocId: docRef.id
      }).catch(() => console.warn("Could not notify support about the new ticket."))

      setNewTicket({ subject: "", message: "", name: "", email: "" })
      setTimeout(() => {
        setActiveTab("tickets")
        setSubmitStatus("idle")
      }, 2000)
    } catch (e) {
      setSubmitStatus("error")
    }
  }

  const handleFeedbackSubmit = async (e: React.FormEvent) => {
    e.preventDefault()
    if (feedbackSubmitStatus === "submitting" || !feedbackRating || !feedbackMessage.trim()) return

    setFeedbackSubmitStatus("submitting")
    try {
      const headers = new Headers({ "Content-Type": "application/json" })
      if (user) headers.set("Authorization", `Bearer ${await user.getIdToken()}`)
      const response = await fetch("/api/feedback", {
        method: "POST",
        headers,
        body: JSON.stringify({ rating: feedbackRating, category: feedbackCategory, message: feedbackMessage.trim() }),
      })
      if (response.status === 429) {
        setFeedbackSubmitStatus("limited")
        return
      }
      if (!response.ok) throw new Error("Feedback request did not succeed.")

      setFeedbackSubmitStatus("success")
      setFeedbackMessage("")
      setFeedbackRating(0)
      setFeedbackCategory("general")
      setTimeout(() => setFeedbackSubmitStatus("idle"), 3000)
    } catch {
      console.error("Could not submit feedback.")
      setFeedbackSubmitStatus("error")
    }
  }

  return (
    <div className="mx-auto w-full max-w-5xl min-h-[75vh] px-5 py-12 sm:px-8 sm:py-16">
      <header className="mb-8 max-w-3xl">
        <h1 className="text-4xl font-bold tracking-tight">Support &amp; FAQ</h1>
        <p className="mt-3 leading-relaxed text-zinc-700 dark:text-zinc-300">Find answers about restoring photos, or <a className="underline" href="mailto:takeoutfix.support@gmail.com">email the TakeoutFix team</a> for help.</p>
      </header>
      <div className="flex flex-col md:flex-row gap-8">
        
        {/* SIDEBAR NAVIGATION */}
        <nav aria-label="Support sections" className="grid grid-cols-2 gap-2 md:block md:w-52 md:shrink-0 md:space-y-2">
          {SUPPORT_SECTIONS.map(({ id, label }) => (
            <button
              key={id}
              type="button"
              onClick={() => setActiveTab(id)}
              aria-controls="support-content"
              aria-current={activeTab === id ? 'page' : undefined}
              className={`support-nav-btn min-h-11 w-full rounded-md px-3 py-2 text-left text-sm font-semibold ${activeTab === id ? 'bg-zinc-200 text-zinc-900 dark:bg-zinc-800 dark:text-zinc-100' : 'text-zinc-700 hover:bg-zinc-100 dark:text-zinc-300 dark:hover:bg-zinc-900'}`}
            >
              {label}
            </button>
          ))}
        </nav>
 
        {/* CONTENT AREA */}
        <div id="support-content" className="min-w-0 flex-1">
              {/* FAQ CONTENT */}
              {activeTab === "faq" && (
                <div className="space-y-6">
                  <h2 className="text-xl font-bold mb-4">Frequently Asked Questions</h2>
                  <p className="text-sm">
                    <a className="underline" href="/restore-data#before-after">See a restored photo example</a>{" · "}
                    <a className="underline" href="/contact#restore-report">What to include in a bug report</a>
                  </p>
                  <div className="divide-y divide-zinc-200 border-y border-zinc-200 dark:divide-zinc-800 dark:border-zinc-800">
                    {faqItems.map(faq => (
                      <details key={faq.id} className="py-4">
                        <summary className="cursor-pointer font-semibold text-zinc-900 dark:text-zinc-100">
                          {faq.q}
                        </summary>
                        <div className="mt-3 whitespace-pre-wrap leading-relaxed text-zinc-700 dark:text-zinc-300">
                          {renderBoldText(String(faq.a))}
                        </div>
                      </details>
                    ))}
                  </div>
                </div>
              )}

              {/* NEW TICKET CONTENT */}
              {activeTab === "new" && (
                <div>
                  <h2 className="text-xl font-bold mb-6">Submit a Support Request</h2>
                  
                  {!user && (
                    <p className="mb-4 text-sm text-zinc-700 dark:text-zinc-300">
                      <a href="/login" className="font-semibold underline">Sign in</a> to submit a ticket, or email{" "}
                      <a href="mailto:takeoutfix.support@gmail.com" className="underline">takeoutfix.support@gmail.com</a> directly.
                    </p>
                  )}
                    <form onSubmit={handleSubmit} className="space-y-4">
                      {submitStatus === "success" ? (
                        <div role="status" className="space-y-1 rounded-lg border border-border bg-background px-5 py-4">
                          <h3 className="font-semibold">Ticket submitted</h3>
                          <p className="text-sm text-muted-foreground">You can check your request under Your Support Tickets.</p>
                        </div>
                      ) : (
                        <Card className="border-zinc-200 bg-zinc-50 shadow-none dark:border-zinc-800 dark:bg-zinc-900">
                          <CardContent className="pt-6 space-y-4">
                            <div>
                              <label htmlFor="support-subject" className="mb-1 block text-sm font-medium">Subject</label>
                              <Input 
                                id="support-subject"
                                value={newTicket.subject}
                                onChange={(e) => setNewTicket({...newTicket, subject: e.target.value})}
                                required
                                maxLength={160}
                                placeholder="Brief description of the issue"
                              />
                            </div>
                            <div>
                              <label htmlFor="support-message" className="mb-1 block text-sm font-medium">Message</label>
                              <Textarea 
                                id="support-message"
                                value={newTicket.message}
                                onChange={(e) => setNewTicket({...newTicket, message: e.target.value})}
                                required
                                maxLength={4000}
                                placeholder="Detailed explanation..."
                                className="min-h-[150px]"
                              />
                            </div>
                            {submitStatus === "error" && (
                              <p role="alert" className="break-words text-sm text-red-800 dark:text-red-300">We couldn't submit your request. Please try again or email takeoutfix.support@gmail.com.</p>
                            )}
                            <Button 
                              type="submit" 
                              disabled={!user || submitStatus === "submitting"}
                              className="btn-monochrome-primary min-h-11 w-full sm:w-auto"
                            >
                              {submitStatus === "submitting" ? "Submitting..." : "Submit Ticket"}
                            </Button>
                            {user && <p className="break-words text-sm text-muted-foreground">
                              You can also email{" "}
                              <a href="mailto:takeoutfix.support@gmail.com" className="font-medium text-foreground underline underline-offset-4">
                                takeoutfix.support@gmail.com
                              </a>.
                            </p>}
                          </CardContent>
                        </Card>
                      )}
                    </form>
                </div>
              )}

              {/* MY TICKETS CONTENT */}
              {activeTab === "tickets" && (
                <div>
                  <h2 className="text-xl font-bold mb-6">Your Support Tickets</h2>
                  
                  {!user ? (
                    <Card className="border-zinc-200 bg-zinc-50 shadow-none dark:border-zinc-800 dark:bg-zinc-900">
                      <CardContent className="pt-6">
                        <p><a href="/login" className="font-semibold underline">Sign in</a> to view your tickets.</p>
                      </CardContent>
                    </Card>
                  ) : loading ? (
                    <div role="status" className="space-y-3">
                      <span className="sr-only">Loading tickets</span>
                      <Skeleton aria-hidden="true" className="h-16 w-full" />
                      <Skeleton aria-hidden="true" className="h-16 w-full" />
                    </div>
                  ) : ticketsLoadError ? (
                    <div role="alert" className="rounded-lg border border-zinc-200 px-5 py-7 dark:border-zinc-800">
                      <p>Your tickets could not be loaded. Check your connection and try again.</p>
                      <button type="button" onClick={() => void loadTickets()} className="btn-monochrome-secondary mt-3 rounded-md px-3 py-2 text-sm font-semibold">Retry</button>
                    </div>
                  ) : tickets.length === 0 ? (
                    <div className="rounded-lg border border-zinc-200 px-5 py-7 dark:border-zinc-800">
                      <p className="font-semibold">You have no support tickets.</p>
                      <button type="button" onClick={() => setActiveTab('new')} className="btn-monochrome-secondary mt-3 rounded-md px-3 py-2 text-sm font-semibold">Open a ticket</button>
                    </div>
                  ) : (
                    <div className="space-y-4">
                      {tickets.map((ticket) => (
                          <Card key={ticket.id} className="overflow-hidden border-zinc-200 bg-zinc-50 shadow-none dark:border-zinc-800 dark:bg-zinc-900">
                            <button
                              type="button"
                              aria-expanded={expandedTicketId === ticket.id}
                              className="support-nav-btn flex w-full flex-wrap items-center justify-between gap-2 border-b border-zinc-200 px-5 py-4 text-left hover:bg-zinc-100 dark:border-zinc-800 dark:hover:bg-zinc-900"
                              onClick={() => toggleTicketExpand(ticket.id)}
                            >
                              <span className="flex min-w-0 flex-wrap items-center gap-2 font-medium">
                                <span className="rounded bg-muted px-2 py-0.5 font-mono text-xs text-muted-foreground">
                                  {ticket.ticketId || `#${ticket.id.slice(0, 8)}`}
                                </span>
                                <span className="min-w-0 break-words">{ticket.subject}</span>
                              </span>
                              <span className="flex items-center gap-3">
                                <span className={`text-xs px-2.5 py-0.5 rounded-full uppercase tracking-wider font-bold border ${
                                  ticket.status === 'OPEN' ? 'border-amber-600/30 text-amber-800 dark:text-amber-300' :
                                  ticket.status === 'RESOLVED' ? 'border-emerald-600/30 text-emerald-800 dark:text-emerald-300' :
                                  'border-border text-muted-foreground'
                                }`}>
                                  {ticket.status === 'IN_PROGRESS' ? 'IN PROGRESS' : ticket.status}
                                </span>
                                <span aria-hidden="true" className="text-zinc-500 text-xs">{expandedTicketId === ticket.id ? "▲" : "▼"}</span>
                              </span>
                            </button>
                            
                            {expandedTicketId === ticket.id && (
                              <CardContent className="pt-6 space-y-4">
                                <div className="rounded-md border border-border bg-background p-4">
                                  <p className="mb-1.5 text-xs font-semibold text-muted-foreground">Initial message</p>
                                  <p className="whitespace-pre-wrap break-words text-sm text-foreground">{renderBoldText(ticket.message)}</p>
                                </div>

                                {/* Legacy Admin Reply */}
                                {ticket.adminReply && (!ticket.replies || ticket.replies.length === 0) && (
                                  <div className="rounded-md border border-border bg-muted p-4 sm:ml-6">
                                    <p className="mb-1.5 text-xs font-semibold text-muted-foreground">Support response</p>
                                    <p className="whitespace-pre-wrap break-words text-sm text-foreground">{renderBoldText(ticket.adminReply)}</p>
                                    <span className="mt-2 block break-words text-xs text-muted-foreground">Replied by {ticket.repliedBy || "Support"}</span>
                                  </div>
                                )}

                                {/* Thread Replies */}
                                {ticket.replies && ticket.replies.map((reply: any, rIdx: number) => {
                                  const isAdminReply = reply.sender === 'admin'
                                  return (
                                    <div 
                                      key={rIdx} 
                                      className={`rounded-md border border-border p-4 ${
                                        isAdminReply 
                                          ? 'bg-muted sm:ml-6'
                                          : 'bg-background sm:mr-6'
                                      }`}
                                    >
                                      <p className="mb-1.5 break-words text-xs font-semibold text-muted-foreground">
                                        {isAdminReply ? `${reply.senderName || 'Support'} (Support)` : 'You'}
                                      </p>
                                      <p className="whitespace-pre-wrap break-words text-sm text-foreground">{renderBoldText(reply.message)}</p>
                                      <span className="mt-2 block text-xs text-muted-foreground">{new Date(reply.timestamp).toLocaleString()}</span>
                                    </div>
                                  )
                                })}

                                {/* Actions & Follow-up Input */}
                                {ticket.status !== 'CLOSED' ? (
                                  <div className="space-y-3 border-t border-border pt-4">
                                    {ticketActionError && <p role="alert" className="text-sm text-red-800 dark:text-red-300">{ticketActionError}</p>}
                                    {ticket.status === 'RESOLVED' && (
                                      <div className="flex flex-wrap items-center justify-between gap-3 rounded-md border border-border bg-background p-3">
                                        <span className="text-sm text-muted-foreground">Did the support response solve your issue?</span>
                                        <Button 
                                          size="sm" 
                                          className="btn-monochrome-secondary"
                                          onClick={() => handleCloseTicket(ticket.id)}
                                        >
                                          Accept and close
                                        </Button>
                                      </div>
                                    )}

                                    <div>
                                      <label htmlFor="support-follow-up" className="mb-1.5 block text-sm font-medium">Send a follow-up</label>
                                      <Textarea 
                                        id="support-follow-up"
                                        value={followUpText}
                                        onChange={(e) => setFollowUpText(e.target.value)}
                                        maxLength={4000}
                                        placeholder="Type your follow-up message..."
                                      />
                                    </div>
                                    <div className="flex flex-wrap gap-2">
                                      <Button 
                                        className="btn-monochrome-primary"
                                        onClick={() => handleFollowUp(ticket.id)}
                                        disabled={!followUpText.trim()}
                                      >
                                        Send Message
                                      </Button>
                                      {ticket.status !== 'RESOLVED' && (
                                        <Button 
                                          variant="outline" 
                                          className="btn-monochrome-secondary"
                                          onClick={() => handleCloseTicket(ticket.id)}
                                        >
                                          Close Ticket
                                        </Button>
                                      )}
                                    </div>
                                  </div>
                                ) : (
                                  <div className="rounded-md border border-border bg-muted p-3 text-sm text-muted-foreground">
                                    Ticket closed. No further replies can be sent.
                                  </div>
                                )}

                                <div className="border-t border-border pt-2 text-xs text-muted-foreground">
                                  Created: {new Date(ticket.createdAt).toLocaleString()}
                                </div>
                              </CardContent>
                            )}
                          </Card>
                      ))}
                    </div>
                  )}
                </div>
              )}

              {/* FEEDBACK CONTENT */}
              {activeTab === "feedback" && (
                <div>
                  <h2 className="text-xl font-bold mb-6">Give Us Your Feedback</h2>
                  
                  {feedbackSubmitStatus === "success" ? (
                    <div role="status" className="space-y-1 rounded-lg border border-border bg-background px-5 py-4">
                      <h3 className="font-semibold">Feedback submitted</h3>
                      <p className="text-sm text-muted-foreground">Thank you for sharing your feedback.</p>
                    </div>
                  ) : (
                    <form onSubmit={handleFeedbackSubmit} className="space-y-4">
                      {(feedbackSubmitStatus === "error" || feedbackSubmitStatus === "limited") && (
                        <div role="alert" className="break-words rounded-lg border border-red-600/30 bg-background p-3 text-sm text-red-800 dark:text-red-300">
                          {feedbackSubmitStatus === "limited"
                            ? "Too many submissions. Wait a minute and try again."
                            : "We couldn't confirm whether your feedback was received. Please check your connection or email takeoutfix.support@gmail.com."}
                        </div>
                      )}
                      
                      <Card className="border-zinc-200 bg-zinc-50 shadow-none dark:border-zinc-800 dark:bg-zinc-900">
                        <CardContent className="pt-6 space-y-5">
                          <RatingField label="How would you rate your experience?" rating={feedbackRating} onChange={setFeedbackRating} />

                          {/* Category Selector */}
                          <div>
                            <label htmlFor="support-feedback-category" className="mb-1.5 block text-sm font-medium">Feedback category</label>
                            <select
                              id="support-feedback-category"
                              value={feedbackCategory}
                              onChange={(e) => setFeedbackCategory(e.target.value)}
                              className="w-full rounded-md border border-input bg-background px-3 py-2.5 text-sm text-foreground focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
                            >
                              <option value="general">General feedback</option>
                              <option value="feature">Feature request</option>
                              <option value="bug">Bug report</option>
                              <option value="praise">Praise</option>
                            </select>
                          </div>

                          {/* Message */}
                          <div>
                            <label htmlFor="support-feedback-message" className="mb-1.5 block text-sm font-medium">Your message</label>
                            <Textarea 
                              id="support-feedback-message"
                              value={feedbackMessage}
                              onChange={(e) => setFeedbackMessage(e.target.value)}
                              required
                              maxLength={4000}
                              placeholder="What went well? What can we do better? Let us know..."
                              className="min-h-[120px]"
                            />
                          </div>

                          <Button 
                            type="submit" 
                            disabled={feedbackSubmitStatus === "submitting"}
                            className="btn-monochrome-primary min-h-11 w-full sm:w-auto"
                          >
                            {feedbackSubmitStatus === "submitting" ? "Submitting..." : "Submit Feedback"}
                          </Button>
                        </CardContent>
                      </Card>
                    </form>
                  )}
                </div>
              )}
        </div>
      </div>


    </div>
  )
}

function SupportAccountView() {
  const { user, userData } = useAuth();
  // Switching accounts resets ticket results, expanded replies, and drafts together.
  return <SupportPageContent key={user ? `account:${user.uid}` : 'guest'} user={user} userData={userData} />;
}

export default function SupportPage() {
  return (
    <AuthProvider>
      <SupportAccountView />
      <ToastContainer />
    </AuthProvider>
  )
}

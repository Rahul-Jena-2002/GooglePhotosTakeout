import React, { useState, useEffect } from "react"
import { Link } from "react-router-dom"
import { useAuth } from "../../contexts/AuthContext"
import { isVerifiedSuperAdmin } from "../../lib/adminAuth"
import { db } from "../../firebase"
import { doc, setDoc, onSnapshot, collection, addDoc } from "firebase/firestore"
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "../../components/ui/card"
import { Button } from "../../components/ui/button"
import { Settings, MessageSquare, ChevronUp, ChevronDown, Plus, Trash2 } from "lucide-react"
import { useToastStore } from "../../store/useToastStore"
import { useSettingsStore } from "../../store/useSettingsStore"

export default function AdminSettings() {
  const { user, adminData } = useAuth()
  const isSuperAdminEmail = isVerifiedSuperAdmin(user)
  const role = isSuperAdminEmail ? "SUPER_ADMIN" : (adminData?.role || "ADMIN")

  // ─── FAQ ──────────────────────────────────────────────────────────────────
  interface FaqItem { id: string; question: string; answer: string; tag: string; }
  const FAQ_TAGS = ["Guide","Metadata","Privacy","Formats","About","Problem","Limits","Feature","Technical","General"] as const;
  const DEFAULT_FAQS: FaqItem[] = [
    { id: "download-takeout", tag: "Guide",    question: "How do I download my Google Takeout?",                                                        answer: "Go to takeout.google.com, select Google Photos, and create an export. Once finished, download and unzip the folder." },
    { id: "photos-safe",      tag: "Privacy",  question: "Are my photos safe? / Do you see my photos?",                                                   answer: "The browser restore tool processes selected photos and videos on your device without uploading them for restoration. Keep your originals and check the restored copies. Account, support, and other online features may send information to network services." },
    { id: "free-limit",      tag: "General",  question: "Can I try TakeoutFix without paying?",                                                          answer: "The browser tool is free to get started and processes selected media locally. Guest processing limits are shown in the tool; available account features may differ." },
    { id: "offline-work",    tag: "Privacy",  question: "Does this work completely offline?",                                                            answer: "The browser tool processes media locally, but an internet connection is needed to load the site and may be needed for account and other online features. Keep your originals and check the results after processing." },
    { id: "out-of-order",    tag: "Metadata", question: "Why are my photos showing today's date or out of order after exporting from Google Takeout?",   answer: "Some dates and locations in a Takeout export are stored in matching JSON files. A photo app may show a different date if it cannot find the expected metadata. TakeoutFix uses available sidecar information to restore supported fields; check the results in your destination app." },
    { id: "metadata-types",  tag: "Metadata", question: "What metadata can be recovered?",                                                               answer: "TakeoutFix can use available sidecar dates and locations for supported files. Results depend on the export, file format, and information present. Some files or fields may need manual review." },
    { id: "video-support",   tag: "Formats",  question: "Does it support videos?",                                                                       answer: "Yes! We support .mp4 and .mov files alongside standard image formats like .jpg, .heic, and .png." },
    { id: "no-install",      tag: "About",    question: "Can I fix Google Takeout metadata online without downloading any software?",                     answer: "Yes. The browser-based tool does not require a separate installation and processes selected media locally on your device. An internet connection is needed to load the site and optional online features." },
  ];
  const [faqItems, setFaqItems] = useState<FaqItem[]>(DEFAULT_FAQS);
  const [savingFaqs, setSavingFaqs] = useState(false);
  const [maintenance, setMaintenance] = useState(false)
  const [reviewAutoApprove, setReviewAutoApprove] = useState(true)
  const [enablePricingAndPayments, setEnablePricingAndPayments] = useState(false)
  const [promotionMessage, setPromotionMessage] = useState("")
  const [promotionPath, setPromotionPath] = useState("/")
  const [promotionExpiry, setPromotionExpiry] = useState("")
  const [ticketSlaHours, setTicketSlaHours] = useState("24")
  const [freeQuotaMB, setFreeQuotaMB] = useState("500")
  
  const { driveProfile, setDriveProfile } = useSettingsStore()

  const [savingGlobal, setSavingGlobal] = useState(false)
  const [globalSettingsReady, setGlobalSettingsReady] = useState(false)

  // Load global settings and FAQs in real-time
  useEffect(() => {
    const unsubGlobal = onSnapshot(doc(db, "settings", "global"), { includeMetadataChanges: true }, (snap) => {
      if (snap.exists()) {
        const data = snap.data()
        setMaintenance(data.maintenance ?? false)
        setReviewAutoApprove(data.reviewAutoApprove ?? true)
        setEnablePricingAndPayments(data.enablePricingAndPayments ?? false)
        const promotion = data.desktopPromotion
        setPromotionMessage(typeof promotion?.message === "string" ? promotion.message : "")
        setPromotionPath(typeof promotion?.path === "string" ? promotion.path : "/")
        const expiry = new Date(Number(promotion?.endsAt))
        setPromotionExpiry(Number.isFinite(expiry.getTime()) && expiry.getTime() > 0 ? expiry.toISOString().slice(0, 10) : "")
        setTicketSlaHours(String(data.ticketSlaHours ?? "24"))
        setFreeQuotaMB(String(data.freeQuotaMB ?? "500"))
      }
      setGlobalSettingsReady(!snap.metadata.fromCache)
    }, (err) => {
      setGlobalSettingsReady(false)
      console.error("Settings listener error:", err)
    })

    const unsubFaqs = onSnapshot(doc(db, "settings", "faqs"), (snap) => {
      if (snap.exists()) {
        const data = snap.data();
        if (Array.isArray(data.items) && data.items.length > 0) {
          setFaqItems(data.items);
        }
      }
    });

    return () => {
      unsubGlobal()
      unsubFaqs()
    }
  }, [])

  // ─── FAQ handlers ─────────────────────────────────────────────────────────
  const handleSaveFaqs = async () => {
    setSavingFaqs(true);
    try {
      await setDoc(doc(db, "settings", "faqs"), { items: faqItems }, { merge: true });
      useToastStore.getState().addToast("FAQs saved successfully!", "success");
    } catch (e: any) {
      useToastStore.getState().addToast("Failed to save FAQs: " + e.message, "error");
    } finally {
      setSavingFaqs(false);
    }
  };

  const moveFaq = (idx: number, dir: -1 | 1) => {
    const next = idx + dir;
    if (next < 0 || next >= faqItems.length) return;
    setFaqItems(prev => { const a = [...prev]; [a[idx], a[next]] = [a[next], a[idx]]; return a; });
  };

  const updateFaq = (idx: number, field: keyof { id:string; question:string; answer:string; tag:string }, value: string) =>
    setFaqItems(prev => prev.map((f, i) => i === idx ? { ...f, [field]: value } : f));

  const deleteFaq = (idx: number) =>
    setFaqItems(prev => prev.filter((_, i) => i !== idx));

  const addFaq = () =>
    setFaqItems(prev => [...prev, { id: `faq-${Date.now()}`, tag: "General", question: "", answer: "" }]);

  // Ctrl+B / Cmd+B → Bold, Ctrl+I → Italic, Ctrl+U → Underline
  const handleAnswerKeyDown = (e: React.KeyboardEvent<HTMLTextAreaElement>, idx: number) => {
    const isCtrl = e.ctrlKey || e.metaKey;
    if (!isCtrl) return;

    let wrapStart = "";
    let wrapEnd = "";

    if (e.key === "b" || e.key === "B") {
      wrapStart = "**";
      wrapEnd = "**";
    } else if (e.key === "i" || e.key === "I") {
      wrapStart = "*";
      wrapEnd = "*";
    } else if (e.key === "u" || e.key === "U") {
      wrapStart = "<u>";
      wrapEnd = "</u>";
    } else {
      return;
    }

    e.preventDefault();
    const el = e.currentTarget;
    const start = el.selectionStart ?? 0;
    const end   = el.selectionEnd   ?? 0;
    const val   = el.value;
    const selection = val.slice(start, end);
    const newValue = val.slice(0, start) + wrapStart + selection + wrapEnd + val.slice(end);

    updateFaq(idx, 'answer', newValue);
    setTimeout(() => {
      el.selectionStart = start + wrapStart.length;
      el.selectionEnd   = start + wrapStart.length + selection.length;
      el.focus();
    }, 0);
  };

  const handleSaveGlobalSettings = async () => {
    if (!globalSettingsReady) return;
    const message = promotionMessage.trim();
    const path = promotionPath.trim();
    const endsAt = Date.parse(promotionExpiry + "T00:00:00Z");
    if (message && (!Number.isFinite(endsAt) || path.length > 120 ||
        !/^\/(?:[A-Za-z0-9_-]+(?:\/[A-Za-z0-9_-]+)*\/?)?$/.test(path))) {
      useToastStore.getState().addToast("Set a UTC expiry date and a TakeoutFix page path for the desktop offer.", "error");
      return;
    }
    setSavingGlobal(true);
    try {
      await setDoc(doc(db, "settings", "global"), {
        maintenance,
        reviewAutoApprove,
        enablePricingAndPayments,
        desktopPromotion: message ? { message, path, endsAt } : { message: "", path: "/", endsAt: 0 },
        ticketSlaHours: Number(ticketSlaHours),
        freeQuotaMB: Number(freeQuotaMB),
      }, { merge: true });

      await addDoc(collection(db, "admin_activity"), {
        actorUid: adminData?.uid || "system",
        actorName: adminData?.displayName || "Admin",
        actorRole: role,
        action: "GLOBAL_SETTINGS_CHANGE",
        description: `Updated global settings: Maintenance=${maintenance}, AutoApprove=${reviewAutoApprove}, SLA=${ticketSlaHours}h, FreeQuota=${freeQuotaMB}MB.`,
        timestamp: Date.now()
      });

      try {
        const token = await adminData?.getIdToken?.();
        if (token) {
          await fetch("/api/app-config", {
            method: "POST",
            headers: { Authorization: `Bearer ${token}` },
          });
        }
      } catch {
        // Cloudflare cache will still auto-refresh within TTL.
      }

      useToastStore.getState().addToast("System settings updated successfully.", "success");
    } catch (err: any) {
      console.error(err);
      useToastStore.getState().addToast("Failed to save system settings: " + err.message, "error");
    } finally {
      setSavingGlobal(false);
    }
  };

  return (
    <div className="space-y-8 w-full min-w-0 font-sans transition-all duration-300">
      
      {/* Heading */}
      <div>
        <h1 className="text-3xl font-black tracking-tight flex items-center gap-2 text-white">
          <Settings className="w-6 h-6 text-indigo-400" /> System Settings
        </h1>
        <p className="text-zinc-400 text-sm mt-1">Configure global maintenance toggles, auto-approve reviews, and FAQ landing list.</p>
      </div>

      <div className="grid md:grid-cols-2 gap-6">
        {/* Maintenance & Rules */}
        <Card className="bg-zinc-900 border-zinc-800 shadow-none">
          <CardHeader>
            <CardTitle className="text-sm font-semibold flex items-center gap-2 text-zinc-200">
              <Settings className="w-4 h-4 text-emerald-400" /> Storage & Processing Engine
            </CardTitle>
            <CardDescription className="text-zinc-500 text-xs">ExifTool WebAssembly & Drive profile optimizations.</CardDescription>
          </CardHeader>
          <CardContent className="space-y-4">
            <div className="flex flex-col gap-2 p-3.5 bg-zinc-950/40 border border-zinc-800/80 rounded-xl">
              <div className="flex items-center justify-between">
                <span className="text-xs font-bold text-zinc-200">Metadata Engine</span>
                <span className="text-[10px] font-mono bg-emerald-500/10 text-emerald-400 border border-emerald-500/20 px-2 py-0.5 rounded font-bold">
                  100% ExifTool WASM Active
                </span>
              </div>
              <div className="text-[10px] text-zinc-500">
                Deep metadata injection (JPEG, PNG, WebP, HEIC, TIFF, DNG, RAW) runs client-side via WebAssembly zeroperl without server uploads.
              </div>
            </div>

            <div className="flex flex-col gap-2 p-3.5 bg-zinc-950/40 border border-zinc-800/80 rounded-xl">
              <div className="text-xs font-bold text-zinc-200">Drive Concurrency Profile</div>
              <div className="text-[10px] text-zinc-500 mb-1">
                Sequential 1-thread mode prevents head thrashing and mechanical wear on external HDDs and USB sticks.
              </div>
              
              <div className="grid grid-cols-3 gap-2 mt-1">
                <button
                  type="button"
                  onClick={() => setDriveProfile('auto')}
                  className={`py-2 px-1 rounded-lg text-[10px] font-semibold border transition-all ${driveProfile === 'auto' ? 'bg-indigo-600 text-white border-indigo-700 shadow-sm' : 'bg-zinc-100 dark:bg-zinc-900/50 text-zinc-600 dark:text-zinc-400 border-zinc-200 dark:border-zinc-800/80 hover:bg-zinc-200 dark:hover:bg-zinc-800'}`}
                >
                  Auto-Adaptive
                </button>
                <button
                  type="button"
                  onClick={() => setDriveProfile('ssd')}
                  className={`py-2 px-1 rounded-lg text-[10px] font-semibold border transition-all ${driveProfile === 'ssd' ? 'bg-emerald-600 text-white border-emerald-700 shadow-sm' : 'bg-zinc-100 dark:bg-zinc-900/50 text-zinc-600 dark:text-zinc-400 border-zinc-200 dark:border-zinc-800/80 hover:bg-zinc-200 dark:hover:bg-zinc-800'}`}
                >
                  Turbo SSD
                </button>
                <button
                  type="button"
                  onClick={() => setDriveProfile('hdd')}
                  className={`py-2 px-1 rounded-lg text-[10px] font-semibold border transition-all ${driveProfile === 'hdd' ? 'bg-amber-600 text-white border-amber-700 shadow-sm' : 'bg-zinc-100 dark:bg-zinc-900/50 text-zinc-600 dark:text-zinc-400 border-zinc-200 dark:border-zinc-800/80 hover:bg-zinc-200 dark:hover:bg-zinc-800'}`}
                >
                  Low-Wear HDD
                </button>
              </div>
            </div>
          </CardContent>
        </Card>

      </div>

      {/* ─── FAQ Manager ────────────────────────────────────────────────── */}
      <Card className="bg-zinc-900 border-zinc-800 shadow-none">
        <CardHeader>
          <CardTitle className="text-sm font-semibold flex items-center gap-2 text-zinc-200">
            <MessageSquare className="w-4 h-4 text-cyan-400" /> FAQ Manager
          </CardTitle>
          <CardDescription className="text-zinc-500 text-xs">
            Add, edit, reorder, or remove FAQ cards shown on the landing page. Saved independently — click <strong className="text-zinc-400">Save FAQs</strong> below.
          </CardDescription>
        </CardHeader>
        <CardContent className="space-y-3">
          <div className="space-y-3 max-h-[560px] overflow-y-auto pr-1 custom-faq-scroll">
          {faqItems.map((faq, idx) => (
            <div key={faq.id} className="bg-zinc-950/40 border border-zinc-800/70 rounded-xl p-4 space-y-3">

              {/* Row header: reorder + index + tag + delete */}
              <div className="flex items-center gap-2 flex-wrap">
                <div className="flex flex-col gap-0.5 shrink-0">
                  <button type="button" onClick={() => moveFaq(idx, -1)} disabled={idx === 0}
                    className="w-5 h-5 rounded flex items-center justify-center text-zinc-500 hover:text-zinc-200 hover:bg-zinc-800 disabled:opacity-20 transition-all">
                    <ChevronUp className="w-3 h-3" />
                  </button>
                  <button type="button" onClick={() => moveFaq(idx, 1)} disabled={idx === faqItems.length - 1}
                    className="w-5 h-5 rounded flex items-center justify-center text-zinc-500 hover:text-zinc-200 hover:bg-zinc-800 disabled:opacity-20 transition-all">
                    <ChevronDown className="w-3 h-3" />
                  </button>
                </div>

                <span className="text-[10px] text-zinc-600 font-mono w-5 shrink-0 text-center">#{idx + 1}</span>

                <select value={faq.tag} onChange={(e) => updateFaq(idx, 'tag', e.target.value)}
                  className="bg-zinc-900 border border-zinc-800 text-zinc-300 text-[11px] rounded-lg px-2 py-1 focus:outline-none focus:border-cyan-500 cursor-pointer">
                  {FAQ_TAGS.map(t => <option key={t} value={t}>{t}</option>)}
                </select>

                <button type="button" onClick={() => deleteFaq(idx)}
                  className="ml-auto w-7 h-7 rounded-lg flex items-center justify-center text-red-400 hover:bg-red-500/10 border border-transparent hover:border-red-500/20 transition-all shrink-0">
                  <Trash2 className="w-3.5 h-3.5" />
                </button>
              </div>

              {/* Question */}
              <div>
                <label htmlFor={`faq-q-${idx}`} className="text-[10px] text-zinc-500 uppercase tracking-widest font-semibold block mb-1">Question</label>
                <input id={`faq-q-${idx}`} type="text" value={faq.question}
                  onChange={(e) => updateFaq(idx, 'question', e.target.value)}
                  placeholder="e.g. Why are my JSON metadata files missing?"
                  className="w-full bg-zinc-950 border border-zinc-800 rounded-lg px-3 py-1.5 text-[12px] font-semibold text-zinc-100 focus:outline-none focus:border-cyan-500 transition-colors" />
              </div>

              {/* Answer */}
              <div>
                 <div className="flex items-center justify-between mb-1">
                  <label htmlFor={`faq-a-${idx}`} className="text-[10px] text-zinc-500 uppercase tracking-widest font-semibold">Answer</label>
                  <span className="text-[9px] text-zinc-650 bg-zinc-950 border border-zinc-850 rounded px-1.5 py-0.5 font-mono select-none">
                    Ctrl+B = <strong>bold</strong> | Ctrl+I = <em>italic</em> | Ctrl+U = <u>underline</u>
                  </span>
                </div>
                <textarea id={`faq-a-${idx}`} value={faq.answer}
                  onChange={(e) => updateFaq(idx, 'answer', e.target.value)}
                  onKeyDown={(e) => handleAnswerKeyDown(e, idx)}
                  placeholder="Write answer... Use Ctrl+B/I/U to format selection."
                  rows={3}
                  className="w-full bg-zinc-950 border border-zinc-800 rounded-lg px-3 py-2 text-[11px] text-zinc-300 leading-relaxed focus:outline-none focus:border-cyan-500 transition-colors resize-y" />
              </div>
            </div>
          ))}
          </div>

          <button type="button" onClick={addFaq}
            className="flex items-center gap-2 text-[11px] text-cyan-400 hover:text-cyan-300 font-semibold transition-colors mt-1">
            <Plus className="w-3.5 h-3.5" /> Add FAQ
          </button>
        </CardContent>
      </Card>

      {/* FAQ save footer */}
      <div className="flex justify-end gap-3 border-t border-cyan-900/30 pt-4">
        <Button type="button" onClick={handleSaveFaqs} disabled={savingFaqs}
          className="bg-cyan-700 hover:bg-cyan-600 disabled:opacity-50 text-white px-6 h-10 text-xs font-semibold rounded-xl">
          {savingFaqs ? "Saving FAQs…" : "Save FAQs"}
        </Button>
      </div>

      {/* Global save footer */}
      <fieldset disabled={!globalSettingsReady || savingGlobal} className="grid gap-3 rounded-lg border border-zinc-800 p-4 sm:grid-cols-2">
        <legend className="px-2 text-sm font-semibold text-zinc-200">Desktop offer</legend>
        <label className="grid gap-1 text-sm text-zinc-200 sm:col-span-2">
          Message
          <input value={promotionMessage} maxLength={120} onChange={(event) => setPromotionMessage(event.target.value)}
            placeholder="Leave empty to hide the offer" className="rounded border border-zinc-700 bg-zinc-950 px-3 py-2" />
        </label>
        <label className="grid gap-1 text-sm text-zinc-200">
          TakeoutFix page path
          <input value={promotionPath} maxLength={120} onChange={(event) => setPromotionPath(event.target.value)}
            placeholder="/" className="rounded border border-zinc-700 bg-zinc-950 px-3 py-2" />
        </label>
        <label className="grid gap-1 text-sm text-zinc-200">
          Hide at midnight UTC on
          <input type="date" value={promotionExpiry} onChange={(event) => setPromotionExpiry(event.target.value)}
            className="rounded border border-zinc-700 bg-zinc-950 px-3 py-2" />
        </label>
      </fieldset>
      <div className="flex flex-wrap items-center justify-between gap-4 border-t border-zinc-800 pt-6 mt-4">
        <label className="flex items-start gap-3 text-sm text-zinc-200">
          <input type="checkbox" className="mt-1 accent-indigo-500" checked={enablePricingAndPayments} disabled={!globalSettingsReady || savingGlobal}
            onChange={(event) => setEnablePricingAndPayments(event.target.checked)} />
          <span>
            <span className="block font-semibold">Enable pricing and payments</span>
            <span className="block text-xs text-zinc-400">Shows desktop license details after sync and allows an active desktop offer to appear.</span>
          </span>
        </label>
        <Link to="/admin/payment-gateway?tab=preview" className="text-sm font-medium underline underline-offset-4">
          Preview pricing and checkout
        </Link>
        <Button 
          type="button"
          onClick={handleSaveGlobalSettings} 
          disabled={!globalSettingsReady || savingGlobal}
          className="bg-indigo-600 hover:bg-indigo-500 disabled:opacity-50 text-white px-6 h-10 text-xs font-semibold rounded-xl"
        >
          {savingGlobal ? "Saving System Settings..." : "Save System Settings"}
        </Button>
      </div>
    </div>
  )
}

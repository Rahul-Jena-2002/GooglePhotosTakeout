import { useState, useRef, useEffect } from 'react'
import { LifeBuoy, X, MessageSquare, ExternalLink } from 'lucide-react'
import { Link } from 'react-router-dom'
import { useAuth } from '../../contexts/AuthContext'


export default function SupportWidget() {
  const [isOpen, setIsOpen] = useState(false)
  const { user } = useAuth()
  const widgetRef = useRef<HTMLDivElement>(null)


  useEffect(() => {
    function handleClickOutside(event: MouseEvent) {
      if (widgetRef.current && !widgetRef.current.contains(event.target as Node)) {
        setIsOpen(false)
      }
    }
    if (isOpen) {
      document.addEventListener('mousedown', handleClickOutside)
    }
    return () => {
      document.removeEventListener('mousedown', handleClickOutside)
    }
  }, [isOpen])

  return (
    <div className="fixed bottom-6 right-6 z-50 flex flex-col items-end" ref={widgetRef}>
      
      {isOpen && (
        <div
          className="mb-4 w-80 bg-zinc-950 border border-zinc-800 shadow-lg rounded-xl overflow-hidden t-animate-support-widget"
        >
          <div className="p-4 bg-zinc-900/80 border-b border-zinc-800 flex justify-between items-center">
            <div className="flex items-center gap-2">
              <LifeBuoy className="w-5 h-5 text-zinc-200" />
              <h3 className="font-bold text-white">Help & Support</h3>
            </div>
            <button onClick={() => setIsOpen(false)} className="text-zinc-400 hover:text-white transition-colors">
              <X className="w-5 h-5" />
            </button>
          </div>
          
          <div className="p-4 space-y-3">
            <Link to="/support?tab=faq" onClick={() => setIsOpen(false)} className="flex items-center gap-3 p-3 bg-zinc-900 hover:bg-zinc-800 rounded-lg transition-colors border border-zinc-800">
              <div className="bg-zinc-800 p-2 rounded-md">
                <ExternalLink className="w-4 h-4 text-zinc-200" />
              </div>
              <div>
                <div className="text-sm font-medium text-white">Read FAQ</div>
                <div className="text-xs text-zinc-400">Quick answers</div>
              </div>
            </Link>
            
            {!user ? (
              <div className="p-3 bg-red-500/5 border border-red-500/10 rounded-lg text-center">
                <p className="text-xs text-red-200 mb-1">Sign in to contact support</p>
                <a href="mailto:takeoutfix.support@gmail.com" className="text-[10px] text-zinc-400 hover:text-white transition-colors underline block">
                  takeoutfix.support@gmail.com
                </a>
              </div>
            ) : (
              <div className="space-y-2">
                <Link to="/support?tab=new" onClick={() => setIsOpen(false)} className="flex items-center gap-3 p-3 bg-zinc-900 hover:bg-zinc-800 rounded-lg transition-colors border border-zinc-800">
                  <div className="bg-zinc-800 p-2 rounded-md">
                    <MessageSquare className="w-4 h-4 text-zinc-200" />
                  </div>
                  <div>
                    <div className="text-sm font-medium text-white">Open a Ticket</div>
                    <div className="text-xs text-zinc-400">We usually reply within 24h</div>
                  </div>
                </Link>
                <div className="p-2 bg-zinc-900 border border-zinc-800 rounded-lg text-center">
                  <span className="text-[10px] text-zinc-400 block mb-0.5">Or email support directly:</span>
                  <a href="mailto:takeoutfix.support@gmail.com" className="text-[10px] text-zinc-200 hover:text-white underline font-semibold">
                    takeoutfix.support@gmail.com
                  </a>
                </div>
              </div>
            )}
          </div>
        </div>
      )}

      <button
        onClick={() => setIsOpen(!isOpen)}
        aria-label={isOpen ? "Close support widget" : "Open support widget"}
        className="w-12 h-12 bg-zinc-900 dark:bg-zinc-100 text-white dark:text-zinc-900 border border-zinc-800 dark:border-zinc-200 hover:opacity-90 rounded-lg flex items-center justify-center shadow-sm transition-colors"
      >
        {isOpen ? <X className="w-5 h-5" /> : <LifeBuoy className="w-5 h-5" />}
      </button>
    </div>
  )
}

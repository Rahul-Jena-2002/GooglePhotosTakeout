import { Suspense, useEffect, useRef, useState } from "react"
import { Link, Outlet, useLocation } from "react-router-dom"
import { useAuth } from "../../../contexts/AuthContext"
import { isEmulatorDevelopment, isVerifiedSuperAdmin } from "../../../lib/adminAuth"
import { useAdminPresence } from "../../../hooks/useAdminPresence"
import { useTelemetrySync } from "../../../hooks/useTelemetrySync"
import AdminTopbar from "./AdminTopbar"
import AdminLoading from "./AdminLoading"
import {
  LayoutDashboard,
  Users,
  LifeBuoy,
  MessageSquareQuote,
  BarChart3,
  ActivitySquare,
  ShieldCheck,
  Settings,
  ExternalLink,
  Users2,
  X,
  Sliders,
} from "lucide-react"

export default function AdminLayout() {
  const { user, adminData, loading } = useAuth()
  const location = useLocation()
  const drawer = useRef<HTMLDialogElement>(null)
  const [authDelayed, setAuthDelayed] = useState(false)

  useEffect(() => {
    if (!loading) { setAuthDelayed(false); return }
    const timer = window.setTimeout(() => setAuthDelayed(true), 8000)
    return () => window.clearTimeout(timer)
  }, [loading])

  useEffect(() => {
    const desktop = window.matchMedia("(min-width: 768px)")
    const closeOnDesktop = () => {
      if (desktop.matches) drawer.current?.close()
    }
    desktop.addEventListener("change", closeOnDesktop)
    return () => desktop.removeEventListener("change", closeOnDesktop)
  }, [])

  useEffect(() => {
    drawer.current?.close()
  }, [location.key])

  // Activate real-time presence tracking
  useAdminPresence()

  // Keep platform stats in sync in the background when admin is logged in
  useTelemetrySync()

  if (loading) {
    return (
      <div className="min-h-screen bg-background text-foreground">
        {authDelayed ? <div className="mx-auto max-w-5xl px-6 py-10">
          <p role="status" className="text-sm text-muted-foreground">Account verification is taking longer than expected. Check your connection and try again.</p>
          {import.meta.env.DEV && <p className="mt-3 text-sm text-muted-foreground">Local development uses Firebase emulators unless live access is explicitly enabled.</p>}
          <button type="button" onClick={() => window.location.reload()} className="btn-monochrome-primary mt-4 min-h-11 rounded-md px-4">Retry</button>
        </div> : <AdminLoading message="Verifying your account…" />}
      </div>
    )
  }

  if (!user) {
    return (
      <main className="min-h-screen bg-background px-6 py-16 text-foreground">
        <section className="mx-auto max-w-xl space-y-4">
          <h1 className="text-2xl font-semibold">Sign in to open the Admin Center</h1>
          <p className="text-muted-foreground">Use the account that has access to the Admin Center.</p>
          <a href="/" className="inline-flex min-h-11 items-center underline underline-offset-4">Back to TakeoutFix home</a>
        </section>
      </main>
    )
  }

  const isSuperAdminEmail = isVerifiedSuperAdmin(user)
  const hasAdminAccess = !!adminData || isSuperAdminEmail

  if (!hasAdminAccess) {
    if (typeof window !== "undefined") {
      window.location.href = "/";
    }
    return null;
  }
  const role = isSuperAdminEmail ? "SUPER_ADMIN" : (adminData?.role ?? "")
  const isSuperAdmin = role === "SUPER_ADMIN" || isSuperAdminEmail
  const isAdminOrAbove = ["SUPER_ADMIN", "ADMIN"].includes(role) || isSuperAdminEmail
  const isSupportOrAbove = ["SUPER_ADMIN", "ADMIN", "SUPPORT"].includes(role) || isSuperAdminEmail
  const isModeratorOrAbove = ["SUPER_ADMIN", "ADMIN", "MODERATOR"].includes(role) || isSuperAdminEmail
  const isDev = isEmulatorDevelopment()
  const isDeveloper = role === "DEVELOPER" || isSuperAdmin || isDev

  const navGroups = [
    {
      label: "Operations",
      items: [
        { label: "Dashboard", path: "/admin", icon: LayoutDashboard, show: true },
        { label: "Tool Center", path: "/admin/tool", icon: ActivitySquare, show: true },
        { label: "Users", path: "/admin/users", icon: Users, show: isAdminOrAbove },
        { label: "Tickets", path: "/admin/support", icon: LifeBuoy, show: isSupportOrAbove },
      ],
    },
    {
      label: "Content",
      items: [
        { label: "Reviews", path: "/admin/reviews", icon: MessageSquareQuote, show: isModeratorOrAbove },
        { label: "Statistics", path: "/admin/statistics", icon: BarChart3, show: isAdminOrAbove },
      ],
    },
    {
      label: "System",
      items: [
        { label: "Admin Team", path: "/admin/team", icon: Users2, show: isSuperAdmin },
        { label: "Audit Logs", path: "/admin/audit", icon: ShieldCheck, show: isAdminOrAbove },
        { label: "Settings", path: "/admin/settings", icon: Settings, show: isSuperAdmin || isDev },
        { label: "Dev Options", path: "/admin/dev", icon: Sliders, show: isDeveloper },
      ],
    },
  ]

  const pathname = location.pathname.replace(/\/$/, "")
  const navigation = (
    <>
      <nav aria-label="Admin sections" className="min-h-0 flex-1 space-y-5 overflow-y-auto px-3 py-4">
        {navGroups.map(group => {
          const items = group.items.filter(item => item.show)
          if (!items.length) return null
          return (
            <div key={group.label}>
              <h2 className="mb-1.5 px-3 text-xs font-medium text-muted-foreground">{group.label}</h2>
              <ul className="space-y-0.5">
                {items.map(item => {
                  const current = pathname === item.path ? "page"
                    : item.path !== "/admin" && pathname.startsWith(item.path + "/") ? "location" : undefined
                  const Icon = item.icon
                  return (
                    <li key={item.path}>
                      <Link to={item.path} aria-current={current}
                        className={`admin-nav-link flex min-h-10 items-center gap-3 rounded-md px-3 py-2 text-sm focus-visible:ring-2 focus-visible:ring-ring ${
                          current ? "admin-nav-link-active font-medium" : "admin-nav-link-inactive"
                        }`}
                        onClick={() => drawer.current?.close()}>
                        <Icon aria-hidden="true" className="admin-nav-icon h-4 w-4 shrink-0" />
                        {item.label}
                      </Link>
                    </li>
                  )
                })}
              </ul>
            </div>
          )
        })}
      </nav>
      <div className="border-t border-border p-3">
        <a href="/" className="flex min-h-10 items-center gap-3 rounded-md px-3 text-sm text-muted-foreground hover:bg-accent hover:text-accent-foreground focus-visible:ring-2 focus-visible:ring-ring">
          <ExternalLink aria-hidden="true" className="h-4 w-4 shrink-0" />
          Open website
        </a>
      </div>
    </>
  )

  return (
    <div className="admin-layout-root flex h-dvh overflow-hidden bg-background font-sans text-foreground">
      <dialog ref={drawer} id="admin-navigation" aria-labelledby="admin-navigation-title"
        className="admin-sidebar fixed inset-y-0 left-0 right-auto m-0 h-dvh max-h-none w-64 max-w-[85vw] border-r border-border bg-muted p-0 text-foreground backdrop:bg-black/60 md:hidden"
        onClick={event => {
          if (event.target === event.currentTarget) event.currentTarget.close()
        }}>
        <div className="flex h-full flex-col">
          <div className="flex items-center justify-between gap-2 border-b border-border px-4 py-3">
            <h2 id="admin-navigation-title" className="font-semibold">Admin navigation</h2>
            <button type="button" onClick={() => drawer.current?.close()} aria-label="Close admin navigation"
              className="inline-flex h-11 w-11 items-center justify-center rounded-md hover:bg-accent focus-visible:ring-2 focus-visible:ring-ring">
              <X aria-hidden="true" className="h-4 w-4" />
            </button>
          </div>
          {navigation}
        </div>
      </dialog>

      <aside className="admin-sidebar hidden w-60 shrink-0 flex-col border-r border-border bg-muted md:flex">
        <div className="border-b border-border px-5 py-4">
          <p className="font-semibold">TakeoutFix</p>
          <p className="text-sm text-muted-foreground">Admin Center</p>
        </div>
        {navigation}
      </aside>

      {/* ─── MAIN CONTENT ─── */}
      <main className="flex min-w-0 flex-1 flex-col overflow-hidden">
        <div className="flex-shrink-0">
          <AdminTopbar onMenuClick={() => drawer.current?.showModal()} />
        </div>
        <div className={location.pathname === "/admin/tool"
          ? "min-h-0 w-full flex-1 overflow-hidden"
          : "min-h-0 flex-1 overflow-y-auto p-4 sm:p-6 md:p-8"}>
          <Suspense fallback={<AdminLoading message="Loading admin page…" />}>
            <div key={location.pathname} className="h-full">
              <Outlet />
            </div>
          </Suspense>
        </div>
      </main>

    </div>
  )
}

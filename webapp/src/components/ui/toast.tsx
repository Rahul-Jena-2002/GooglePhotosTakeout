import { useToastStore } from "../../store/useToastStore"

const TOAST_TITLES = {
  success: "Success",
  error: "Error",
  warning: "Warning",
  info: "Notification",
}

export function ToastContainer() {
  const { toasts } = useToastStore()

  return (
    <div aria-live="polite"
      className="fixed top-20 right-4 z-[9999] flex w-[calc(100%-2rem)] max-w-xs flex-col gap-2 pointer-events-none">
      {toasts.map((toast) => (
        <div key={toast.id} className="pointer-events-auto rounded-lg border border-border bg-background p-4 text-foreground [overflow-wrap:anywhere]">
          <strong className="block text-sm font-semibold">{toast.title || TOAST_TITLES[toast.type]}</strong>
          <p className="mt-1 text-sm leading-relaxed text-muted-foreground">{toast.message}</p>
        </div>
      ))}
    </div>
  )
}

export default function AdminLoading({ message }: { message: string }) {
  return (
    <div className="mx-auto w-full max-w-5xl space-y-5 px-6 py-10">
      <p role="status" className="text-sm text-muted-foreground">{message}</p>
      <div aria-hidden="true" className="space-y-4 motion-safe:animate-pulse">
        <div className="h-8 w-48 max-w-full rounded-md bg-muted" />
        <div className="h-24 rounded-md border border-border bg-muted" />
        <div className="h-40 rounded-md border border-border bg-muted" />
      </div>
    </div>
  )
}

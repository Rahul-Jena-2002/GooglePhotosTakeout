import { useState, useEffect, useRef, type FormEvent } from "react"
import { AuthProvider, useAuth } from "../../contexts/AuthContext"
import { Button } from "../../components/ui/button"
import { doc, updateDoc } from "firebase/firestore"
import { db } from "../../firebase"
import { ToastContainer } from "../../components/ui/toast"
import { useToastStore } from "../../store/useToastStore"
import { AuthenticatorSettings } from "./AuthenticatorSettings"

export function ProfileLoading() {
  return (
    <div className="mx-auto min-h-[70vh] w-full max-w-2xl space-y-5 px-6 py-16">
      <p role="status" className="text-sm text-muted-foreground">Loading your profile…</p>
      <div aria-hidden="true" className="space-y-4 motion-safe:animate-pulse">
        <div className="h-10 w-48 max-w-full rounded-md bg-muted" />
        <div className="h-40 rounded-md border border-border bg-muted" />
        <div className="h-24 rounded-md border border-border bg-muted" />
      </div>
    </div>
  )
}

function ProfilePageContent() {
  const { user, loading } = useAuth()
  if (loading) return <ProfileLoading />
  if (!user) {
    return (
      <section className="mx-auto min-h-[70vh] max-w-xl space-y-4 px-6 py-16">
        <h1 className="text-2xl font-semibold">Sign in to view your profile</h1>
        <a href="/login" className="btn-monochrome-primary inline-flex min-h-11 items-center rounded-md px-4">Sign in</a>
      </section>
    )
  }
  return <AccountProfile key={user.uid} user={user} />
}

function AccountProfile({ user }: { user: NonNullable<ReturnType<typeof useAuth>["user"]> }) {
  const { userData: account, logout, deleteAccount, refreshUserData } = useAuth()
  const userData = account?.uid === user.uid ? account : null

  const [isEditing, setIsEditing] = useState(false)
  const [firstName, setFirstName] = useState("")
  const [lastName, setLastName] = useState("")
  const [errorMsg, setErrorMsg] = useState("")
  const [successMsg, setSuccessMsg] = useState("")
  const [saveLoading, setSaveLoading] = useState(false)
  const [failedPhotoUrl, setFailedPhotoUrl] = useState<string | null>(null)
  const [deleteLoading, setDeleteLoading] = useState(false)
  const [deletePassword, setDeletePassword] = useState("")
  const [deleteError, setDeleteError] = useState("")
  const deleteDialog = useRef<HTMLDialogElement>(null)
  const cancelDelete = useRef<HTMLButtonElement>(null)
  const firstNameInput = useRef<HTMLInputElement>(null)
  const editButton = useRef<HTMLButtonElement>(null)
  const restoreEditFocus = useRef(false)

  useEffect(() => {
    if (isEditing) {
      firstNameInput.current?.focus()
    } else if (restoreEditFocus.current) {
      editButton.current?.focus()
      restoreEditFocus.current = false
    }
  }, [isEditing])

  function startEdit() {
    setFirstName(userData?.firstName || "")
    setLastName(userData?.lastName || "")
    setSuccessMsg("")
    setErrorMsg("")
    restoreEditFocus.current = true
    setIsEditing(true)
  }

  function cancelEdit() {
    setErrorMsg("")
    setIsEditing(false)
  }

  const handleSaveProfile = async (e: FormEvent) => {
    e.preventDefault();

    setErrorMsg("");
    setSuccessMsg("");
    setSaveLoading(true);

    const cleanFirstName = firstName.trim();
    const cleanLastName = lastName.trim();

    // Validations
    if (!cleanFirstName || !cleanLastName) {
      setErrorMsg("First name and last name are required.");
      setSaveLoading(false);
      return;
    }

    try {
      // Update Firestore user document
      const userRef = doc(db, "users", user.uid);
      const updatedDisplayName = `${cleanFirstName} ${cleanLastName}`.trim();
      
      await updateDoc(userRef, {
        firstName: cleanFirstName,
        lastName: cleanLastName,
        displayName: updatedDisplayName
      });

      // Update Firebase Auth user profile
      const { updateProfile } = await import("firebase/auth");
      await updateProfile(user, {
        displayName: updatedDisplayName
      });

      // Refresh data
      await refreshUserData();
      setIsEditing(false);
      setSuccessMsg("Profile updated.");
    } catch {
      setErrorMsg("Failed to update profile. Please try again.");
    } finally {
      setSaveLoading(false);
    }
  };

  const handleSignOut = async () => {
    try {
      await logout()
      if (typeof window !== 'undefined') window.location.href = "/"
    } catch (error) {
      const message = error instanceof Error && error.message.includes('restore is already open')
        ? 'Finish or cancel the active restore before signing out.'
        : 'Could not sign out. Check your connection and try again.'
      useToastStore.getState().addToast(message, "error")
    }
  }

  const usesGoogleSignIn = user?.providerData.some((provider) => provider.providerId === "google.com") ?? false
  const requiresPassword = !usesGoogleSignIn && (user?.providerData.some((provider) => provider.providerId === "password") ?? false)

  const handleDeleteAccount = () => {
    setDeleteError("");
    setDeletePassword("");
    deleteDialog.current?.showModal();
    cancelDelete.current?.focus();
  }

  const confirmDeleteAccount = async () => {
    setDeleteError("");
    setDeleteLoading(true);
    try {
      const localDataCleared = await deleteAccount(deletePassword || undefined);
      if (!localDataCleared) {
        window.alert("Your account was deleted, but some browser data could not be cleared. Clear this site's data in your browser settings.");
      }
      window.location.href = "/";
    } catch (err: any) {
      setDeleteError(err?.code === "auth/wrong-password" || err?.code === "auth/invalid-credential"
        ? "That password could not be verified. Check it and try again."
        : err?.code === "auth/requires-recent-login"
          ? "Please sign in again and retry account deletion."
          : err?.code === "unavailable" || err?.code === "auth/network-request-failed"
            ? "Could not reach the account service. Some account data may already have been removed. Reconnect and try again, or contact takeoutfix.support@gmail.com."
          : err instanceof Error && err.message.startsWith("This account has records that require support")
            ? err.message
            : "Account deletion could not be completed. Some account data may already have been removed. Please try again or contact takeoutfix.support@gmail.com.");
      setDeleteLoading(false);
    }
  }

  if (userData?.suspended) {
    return (
      <section className="mx-auto min-h-[70vh] max-w-xl space-y-4 px-6 py-16">
        <h1 className="text-2xl font-semibold">Account suspended</h1>
        <p className="text-muted-foreground">Contact support for help with your account.</p>
        <div className="flex flex-wrap items-center gap-4">
          <a href="/support" className="inline-flex min-h-11 items-center underline underline-offset-4">Contact support</a>
          <Button type="button" variant="outline" onClick={handleSignOut}>Sign out</Button>
        </div>
      </section>
    )
  }

  const photoUrl = user.photoURL || userData?.photoURL
  const initial = (userData?.firstName || user.displayName || user.email || "U").charAt(0).toUpperCase()
  const inputStyle = "mt-1 w-full rounded-md border border-input bg-background px-3 py-2 text-sm text-foreground focus-visible:ring-2 focus-visible:ring-ring"
  const profileFields = [
    ["First name", userData?.firstName],
    ["Last name", userData?.lastName],
    ["Email address", user.email],
    ["Username", userData?.username ? "@" + userData.username : null],
    ["Plan", userData?.plan?.replace(/_/g, " ")],
  ]

  return (
    <div className="mx-auto min-h-[70vh] max-w-2xl space-y-8 px-6 py-16">
      <header className="flex items-center gap-4 border-b border-border pb-5">
        <div aria-hidden="true" className="flex h-12 w-12 shrink-0 items-center justify-center overflow-hidden rounded-full border border-border bg-muted font-semibold">
          {photoUrl && failedPhotoUrl !== photoUrl
            ? <img src={photoUrl} alt="" referrerPolicy="no-referrer" onError={() => setFailedPhotoUrl(photoUrl)} className="h-full w-full object-cover" />
            : initial}
        </div>
        <h1 className="text-2xl font-semibold tracking-tight sm:text-3xl">Profile settings</h1>
      </header>

      <section aria-labelledby="profile-details-heading" className="space-y-4">
        <h2 id="profile-details-heading" className="text-lg font-semibold">Account details</h2>
        {successMsg && <p role="status" className="text-sm text-foreground">{successMsg}</p>}
        {errorMsg && <p role="alert" className="text-sm text-destructive">{errorMsg}</p>}
        {isEditing ? (
          <form onSubmit={handleSaveProfile} className="space-y-4">
            <fieldset disabled={saveLoading} className="min-w-0 space-y-4">
              <label className="block text-sm font-medium">
                First name
                <input ref={firstNameInput} type="text" autoComplete="given-name" value={firstName}
                  onChange={event => setFirstName(event.target.value)} required className={inputStyle} />
              </label>
              <label className="block text-sm font-medium">
                Last name
                <input type="text" autoComplete="family-name" value={lastName}
                  onChange={event => setLastName(event.target.value)} required className={inputStyle} />
              </label>
              <p className="text-sm text-muted-foreground">Username changes are currently unavailable.</p>
              <div className="flex flex-wrap gap-3">
                <Button type="button" variant="outline" onClick={cancelEdit}>Cancel</Button>
                <Button type="submit" className="btn-monochrome-primary">{saveLoading ? "Saving changes…" : "Save changes"}</Button>
              </div>
            </fieldset>
          </form>
        ) : (
          <>
            <dl className="divide-y divide-border border-y border-border">
              {profileFields.map(([label, value]) => (
                <div key={label} className="grid gap-x-4 gap-y-1 py-3 text-sm sm:grid-cols-[10rem_minmax(0,1fr)]">
                  <dt className="text-muted-foreground">{label}</dt>
                  <dd className="min-w-0 break-words">{value || "Unavailable"}</dd>
                </div>
              ))}
            </dl>
            <div className="flex flex-wrap gap-3">
              <Button ref={editButton} type="button" variant="outline" onClick={startEdit}>Edit name</Button>
              <Button type="button" variant="outline" onClick={handleSignOut}>Sign out</Button>
            </div>
          </>
        )}
      </section>

      <AuthenticatorSettings user={user} />

      <section className="space-y-3 border-y border-border py-5" aria-labelledby="delete-account-heading">
        <h2 id="delete-account-heading" className="text-lg font-semibold">Delete account</h2>
        <p className="text-sm text-muted-foreground">Request permanent removal of your account and associated TakeoutFix cloud records. Some records require support review. Files processed locally stay on your device.</p>
        <a href="/privacy#account-deletion" className="inline-block text-sm underline underline-offset-4">Review what account deletion removes</a>
        <div>
          <Button type="button" onClick={handleDeleteAccount} disabled={deleteLoading || saveLoading} variant="outline">Delete my account</Button>
        </div>
      </section>

      <dialog ref={deleteDialog} aria-labelledby="delete-confirm-title" aria-describedby="delete-confirm-description"
        onCancel={event => { if (deleteLoading) event.preventDefault() }}
        onClose={() => { setDeletePassword(""); setDeleteError("") }}
        className="fixed inset-0 m-auto w-[calc(100%-2rem)] max-w-md max-h-[90dvh] overflow-y-auto rounded-lg border border-border bg-background p-6 text-foreground backdrop:bg-black/60">
        <h2 id="delete-confirm-title" className="text-lg font-semibold">Permanently delete your account?</h2>
        <p id="delete-confirm-description" className="mt-2 text-sm text-muted-foreground">
          Account deletion requires an internet connection and cannot be undone.
        </p>
        {requiresPassword && (
          <label className="mt-4 block text-sm font-medium">
            Confirm with your password
            <input type="password" autoComplete="current-password" value={deletePassword} disabled={deleteLoading}
              onChange={event => setDeletePassword(event.target.value)} className={inputStyle} />
          </label>
        )}
        {usesGoogleSignIn && <p className="mt-4 text-sm text-muted-foreground">Google will ask you to confirm your sign-in before deletion.</p>}
        {deleteError && <p className="mt-4 text-sm text-destructive" role="alert">{deleteError}</p>}
        <div className="mt-5 flex flex-wrap justify-end gap-3">
          <Button ref={cancelDelete} type="button" variant="outline" disabled={deleteLoading} onClick={() => deleteDialog.current?.close()}>Cancel</Button>
          <Button type="button" variant="destructive" disabled={deleteLoading || (requiresPassword && !deletePassword)} onClick={confirmDeleteAccount}>
            {deleteLoading ? "Deleting account…" : "Permanently delete"}
          </Button>
        </div>
      </dialog>

      <a href="/dashboard" className="inline-flex min-h-11 items-center text-sm underline underline-offset-4">Back to account dashboard</a>
    </div>
  )
}

export default function ProfilePage() {
  return (
    <AuthProvider>
      <ProfilePageContent />
      <ToastContainer />
    </AuthProvider>
  )
}

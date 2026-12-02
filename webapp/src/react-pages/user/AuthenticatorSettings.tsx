import { useEffect, useRef, useState, type FormEvent } from "react";
import {
  EmailAuthProvider, GoogleAuthProvider, multiFactor,
  reauthenticateWithCredential, reauthenticateWithPopup,
  TotpMultiFactorGenerator, type TotpSecret, type User,
} from "firebase/auth";
import { auth } from "../../firebase";
import { Button } from "../../components/ui/button";
import { Input } from "../../components/ui/input";
import { authErrorCode } from "../../lib/authErrors";

export function AuthenticatorSettings({ user }: { user: User }) {
  const [enrolled, setEnrolled] = useState(() =>
    multiFactor(user).enrolledFactors.some(factor => factor.factorId === TotpMultiFactorGenerator.FACTOR_ID));
  const [password, setPassword] = useState("");
  const [setup, setSetup] = useState<TotpSecret | null>(null);
  const [code, setCode] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const codeInput = useRef<HTMLInputElement>(null);
  const usesGoogle = user.providerData.some(provider => provider.providerId === "google.com");
  const usesPassword = user.providerData.some(provider => provider.providerId === "password");
  const canEnroll = Boolean(user.emailVerified && user.email && (usesGoogle || usesPassword));

  useEffect(() => {
    if (!setup) return;
    const deadline = Date.parse(setup.enrollmentCompletionDeadline);
    if (!Number.isFinite(deadline)) return;
    const timer = window.setTimeout(() => {
      setSetup(null);
      setCode("");
      setError("The setup key expired. Start setup again.");
    }, Math.max(0, deadline - Date.now()));
    return () => window.clearTimeout(timer);
  }, [setup]);

  useEffect(() => { if (setup && !busy) codeInput.current?.focus(); }, [setup, busy]);

  async function startSetup(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (busy || !canEnroll || auth?.currentUser !== user || !user.email) return;
    setBusy(true);
    setError("");
    setPassword("");
    try {
      if (usesGoogle) {
        await reauthenticateWithPopup(user, new GoogleAuthProvider());
      } else {
        await reauthenticateWithCredential(user, EmailAuthProvider.credential(user.email, password));
      }
      if (auth.currentUser !== user) return;
      const session = await multiFactor(user).getSession();
      const secret = await TotpMultiFactorGenerator.generateSecret(session);
      if (auth.currentUser === user) setSetup(secret);
    } catch (failure) {
      const reason = authErrorCode(failure);
      if (reason === "auth/popup-closed-by-user" || reason === "auth/cancelled-popup-request") return;
      setError(reason === "auth/operation-not-allowed" || reason === "auth/unsupported-first-factor"
        ? "Authenticator setup is unavailable for this account."
        : reason === "auth/invalid-credential" || reason === "auth/wrong-password" || reason === "auth/user-mismatch"
          ? "Use the credentials for this account and try again."
          : "Could not start authenticator setup. Check your connection and try again.");
    } finally {
      setBusy(false);
    }
  }

  async function finishSetup(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (busy || !setup || code.length !== setup.codeLength || auth?.currentUser !== user) return;
    setBusy(true);
    setError("");
    setCode("");
    try {
      const assertion = TotpMultiFactorGenerator.assertionForEnrollment(setup, code);
      await multiFactor(user).enroll(assertion, "Authenticator app");
      if (auth.currentUser === user) {
        setSetup(null);
        setError("");
        setEnrolled(true);
      }
    } catch (failure) {
      const reason = authErrorCode(failure);
      if (reason === "auth/session-expired" || reason === "auth/requires-recent-login") {
        setSetup(null);
        setError("The setup session expired. Start setup again.");
      } else {
        setError(reason === "auth/invalid-verification-code"
          ? "That code didn’t match. Try the current code from your app."
          : "Could not verify the code. Check your connection and try again.");
      }
    } finally {
      setBusy(false);
    }
  }

  return (
    <section aria-labelledby="authenticator-heading" className="space-y-3">
      <h2 id="authenticator-heading" className="text-lg font-semibold">Two-step verification</h2>
      {enrolled ? (
        <p role="status" className="text-sm text-muted-foreground">An authenticator app protects your sign-ins.</p>
      ) : setup ? (
        <form onSubmit={finishSetup} className="space-y-3">
          <p className="text-sm text-muted-foreground">Add a time-based account in your authenticator app and enter this setup key. Keep the key private.</p>
          <code className="block w-fit max-w-full break-all rounded-md border border-border bg-muted px-3 py-2 text-sm">{setup.secretKey}</code>
          <label className="block max-w-xs space-y-1 text-sm font-medium">
            Authenticator code
            <Input ref={codeInput} inputMode="numeric" autoComplete="one-time-code" value={code} disabled={busy}
              onChange={event => setCode(event.target.value.replace(/[^0-9]/g, "").slice(0, setup.codeLength))} />
          </label>
          <div className="flex flex-wrap gap-2">
            <Button type="submit" className="btn-monochrome-primary" disabled={busy || code.length !== setup.codeLength}>
              {busy ? "Verifying…" : "Enable two-step verification"}
            </Button>
            <Button type="button" variant="outline" disabled={busy}
              onClick={() => { setSetup(null); setCode(""); setError(""); }}>Cancel setup</Button>
          </div>
        </form>
      ) : canEnroll ? (
        <form onSubmit={startSetup} className="space-y-3">
          <p className="text-sm text-muted-foreground">Add an authenticator app and confirm your identity to get started. Keep access to your authenticator for future sign-ins.</p>
          <p className="text-sm text-muted-foreground">To connect the desktop app with an authenticator, choose “Sign in on the website” in the app’s sign-in dialog.</p>
          {!usesGoogle && (
            <label className="block max-w-xs space-y-1 text-sm font-medium">
              Current password
              <Input type="password" autoComplete="current-password" value={password} disabled={busy}
                onChange={event => setPassword(event.target.value)} required />
            </label>
          )}
          <Button type="submit" variant="outline" disabled={busy || (!usesGoogle && !password)}>
            {busy ? "Starting setup…" : usesGoogle ? "Confirm with Google" : "Set up an authenticator"}
          </Button>
        </form>
      ) : (
        <p className="text-sm text-muted-foreground">{user.emailVerified
          ? "Authenticator setup is available for Google and email-password accounts."
          : "Verify your email address before setting up an authenticator."}</p>
      )}
      {error && !enrolled && <p role="alert" className="text-sm text-destructive">{error}</p>}
    </section>
  );
}

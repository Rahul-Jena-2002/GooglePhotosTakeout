import { useEffect, useId, useRef, useState, type FormEvent } from "react";
import { TotpMultiFactorGenerator, type MultiFactorResolver, type User } from "firebase/auth";
import { Input } from "../../components/ui/input";
import { authErrorCode } from "../../lib/authErrors";

export function TotpChallenge({ resolver, onVerified, onCancel, onVerifying }: {
  resolver: MultiFactorResolver;
  onVerified: (user: User) => void | Promise<void>;
  onCancel: () => void;
  onVerifying?: (verifying: boolean) => void;
}) {
  const id = useId();
  const codeInput = useRef<HTMLInputElement>(null);
  const factors = resolver.hints.filter(hint => hint.factorId === TotpMultiFactorGenerator.FACTOR_ID);
  const [factor, setFactor] = useState(factors[0].uid);
  const [code, setCode] = useState("");
  const [verifying, setVerifying] = useState(false);
  const [error, setError] = useState("");
  useEffect(() => { if (!verifying) codeInput.current?.focus(); }, [verifying]);

  async function verify(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (verifying || !/^[0-9]{6}$/.test(code)) return;
    setVerifying(true);
    onVerifying?.(true);
    setError("");
    let user: User;
    try {
      const assertion = TotpMultiFactorGenerator.assertionForSignIn(factor, code);
      ({ user } = await resolver.resolveSignIn(assertion));
    } catch (failure) {
      const reason = authErrorCode(failure);
      setError(reason === "auth/invalid-verification-code"
        ? "That code didn’t match. Enter the current code from your authenticator app."
        : reason === "auth/network-request-failed"
          ? "Check your internet connection and try again."
          : "Verification could not be completed. Try again or return to sign-in.");
      setCode("");
      setVerifying(false);
      onVerifying?.(false);
      return;
    }
    try {
      await onVerified(user);
    } finally {
      onVerifying?.(false);
    }
  }

  return (
    <form onSubmit={verify} className="space-y-4">
      <p className="text-sm text-muted-foreground">Enter the six-digit code from your authenticator app.</p>
      {factors.length > 1 && (
        <div className="grid gap-1 text-sm">
          <label htmlFor={`${id}-factor`} className="font-medium">Authenticator</label>
          <select id={`${id}-factor`} className="min-h-11 rounded-md border border-border bg-background px-2" value={factor} disabled={verifying}
            onChange={event => { setFactor(event.target.value); setCode(""); setError(""); }}>
            {factors.map((hint, index) => <option key={hint.uid} value={hint.uid}>{hint.displayName || `Authenticator ${index + 1}`}</option>)}
          </select>
        </div>
      )}
      <div className="space-y-1">
        <label htmlFor={id} className="text-sm font-medium">Authenticator code</label>
        <Input ref={codeInput} id={id} inputMode="numeric" autoComplete="one-time-code" value={code} disabled={verifying}
          onChange={event => setCode(event.target.value.replace(/[^0-9]/g, "").slice(0, 6))}
          className="min-h-11" required />
      </div>
      {error && <p role="alert" className="text-sm text-red-700 dark:text-red-300">{error}</p>}
      <div className="flex flex-wrap gap-2">
        <button type="submit" disabled={verifying || code.length !== 6}
          className="btn-monochrome-primary min-h-11 rounded-md px-4 text-sm font-semibold disabled:opacity-60">
          {verifying ? "Verifying…" : "Verify code"}
        </button>
        <button type="button" disabled={verifying} onClick={onCancel}
          className="min-h-11 px-2 text-sm underline underline-offset-4 disabled:opacity-60">Back to sign-in</button>
      </div>
    </form>
  );
}

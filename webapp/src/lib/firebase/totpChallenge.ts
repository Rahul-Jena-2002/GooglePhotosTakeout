import {
  getMultiFactorResolver, TotpMultiFactorGenerator,
  type Auth, type MultiFactorError, type MultiFactorResolver,
} from "firebase/auth";
import { authErrorCode } from "../authErrors";

export const TOTP_REQUIRED_EVENT = "takeoutfix:totp-required";

export function getTotpChallenge(auth: Auth | null, error: unknown): MultiFactorResolver | null {
  if (!auth || authErrorCode(error) !== "auth/multi-factor-auth-required") return null;
  try {
    const resolver = getMultiFactorResolver(auth, error as MultiFactorError);
    return resolver.hints.some(hint => hint.factorId === TotpMultiFactorGenerator.FACTOR_ID) ? resolver : null;
  } catch {
    return null;
  }
}

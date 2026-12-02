type AuthFlow = "signin" | "signup" | "reset" | "google";

export const PASSWORD_RESET_MESSAGE = "If an account exists for that email, you’ll receive a password reset link.";

export function authErrorCode(error: unknown): string | undefined {
  if (typeof error === "object" && error !== null && "code" in error && typeof error.code === "string") {
    return error.code;
  }
}

export function authErrorMessage(error: unknown, flow: AuthFlow): string {
  const code = authErrorCode(error);
  switch (code) {
    case "auth/network-request-failed":
      return "Check your internet connection and try again.";
    case "auth/too-many-requests":
      return "Too many attempts. Wait a few minutes and try again.";
    case "auth/multi-factor-auth-required":
      return "This account requires a second factor. Contact TakeoutFix support for help signing in.";
    case "auth/popup-blocked":
      return "Your browser blocked the Google sign-in window. Allow pop-ups and try again.";
    case "auth/user-not-found":
    case "auth/wrong-password":
    case "auth/invalid-credential":
    case "auth/user-disabled":
      if (flow === "signin") return "Invalid email or password. Please try again.";
      break;
    case "auth/email-already-in-use":
      if (flow === "signup") return "Try signing in or requesting a password reset.";
      break;
    case "auth/weak-password":
      if (flow === "signup") return "Choose a stronger password and try again.";
      break;
  }

  switch (flow) {
    case "signup": return "Could not create an account. Please try again.";
    case "reset": return "Could not request a password reset. Please try again.";
    case "google": return "Could not sign in with Google. Please try again.";
    case "signin": return "Could not sign in. Please try again.";
  }
}

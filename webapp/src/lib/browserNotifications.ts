/**
 * Real-time notification system.
 * Listens to two Firestore sources:
 *  1. `tickets` collection (RESOLVED tickets for the user)
 *  2. `notifications` collection (admin invites, system alerts, etc.)
 *
 * Both are merged and displayed in the navbar bell dropdown.
 * An onSnapshot listener is used for real-time delivery — logged-in users see
 * admin invites the moment they are created, with no page refresh required.
 */

import { auth, db } from "../firebase";
import { sendEmailVerification } from "firebase/auth";
import { collection, query, where, onSnapshot, updateDoc, doc, Timestamp } from "firebase/firestore";

interface NotificationItem {
  id: string;
  type: "ticket_resolved" | "admin_invite" | "system";
  title: string;
  body: string;
  href: string;
  read: boolean;
  createdAt: number; // ms timestamp for sorting
}

let unsubTickets: (() => void) | null = null;
let unsubNotifications: (() => void) | null = null;

let ticketItems: NotificationItem[] = [];
let notifItems: NotificationItem[] = [];
let emailVerificationNeeded = false;
let listenerGeneration = 0;

// ─── Render ───────────────────────────────────────────────────────────────────

export function renderNotifications() {
  renderAll();
}

function renderAll() {
  const all = [...notifItems, ...ticketItems].sort((a, b) => b.createdAt - a.createdAt);
  const unread = all.filter(n => !n.read);

  const badge = document.getElementById("notification-badge");
  const label = document.getElementById("notification-count-label");
  const notifList = document.getElementById("notification-list");

  if (badge) {
    badge.textContent = String(unread.length);
    badge.classList.toggle("hidden", unread.length === 0);
    badge.classList.toggle("flex", unread.length > 0);
  }
  if (label) label.textContent = `${unread.length} unread`;
  document.getElementById("notification-btn")?.setAttribute(
    "aria-label", unread.length > 0 ? `Notifications, ${unread.length} unread` : "Notifications",
  );

  if (notifList) {
    notifList.replaceChildren();
    if (all.length === 0) {
      const empty = document.createElement("div");
      empty.className = "px-4 py-6 text-center text-sm text-foreground";
      empty.textContent = "No notifications";
      notifList.append(empty);
    } else {
      for (const n of all) {
        const link = document.createElement("a");
        link.href = n.href;
        link.className = "block border-b border-border px-4 py-2.5 text-left text-foreground last:border-0 hover:bg-muted focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-ring";
        const content = document.createElement("div");
        const typeLabel = document.createElement("span");
        typeLabel.className = "text-xs";
        if (n.type === "admin_invite") {
          typeLabel.textContent = "Admin Invite";
        } else if (n.type === "ticket_resolved") {
          typeLabel.textContent = "Ticket Resolved";
        } else {
          typeLabel.textContent = "System";
        }
        if (!n.read) typeLabel.append(" · Unread");
        const title = document.createElement("div");
        title.className = "mt-0.5 break-words text-sm font-semibold";
        title.textContent = n.title;
        const body = document.createElement("p");
        body.className = "mt-0.5 line-clamp-2 break-words text-xs text-foreground";
        body.textContent = n.body;
        content.append(typeLabel, title, body);
        link.append(content);
        if (n.type !== "ticket_resolved") {
          link.addEventListener("click", async () => {
            try {
              await updateDoc(doc(db, "notifications", n.id), { read: true });
            } catch {
              console.warn("Could not mark the notification as read.");
            }
          });
        }
        notifList.append(link);
      }
    }
    if (emailVerificationNeeded) {
      const notice = document.createElement("div");
      notice.className = "border-b border-border px-4 py-3 text-sm text-foreground";
      const message = document.createElement("span");
      message.setAttribute("role", "status");
      message.textContent = "Verify your email to see personal notifications. ";
      const button = document.createElement("button");
      button.type = "button";
      button.className = "font-medium underline underline-offset-4";
      button.textContent = "Send verification email";
      button.addEventListener("click", async () => {
        if (!auth?.currentUser) return;
        button.disabled = true;
        try {
          await sendEmailVerification(auth.currentUser);
          message.textContent = "Verification email sent. After verifying, sign in again to see personal notifications.";
          button.remove();
        } catch {
          message.textContent = "Could not send the verification email. Please try again later. ";
          button.disabled = false;
        }
      });
      notice.append(message, button);
      notifList.prepend(notice);
    }
  }
}

// ─── Start real-time listeners ─────────────────────────────────────────────────

export function startNotificationListeners(uid: string, email: string, emailVerified: boolean) {
  stopNotificationListeners();
  const generation = listenerGeneration;
  const isCurrent = () => generation === listenerGeneration && auth?.currentUser?.uid === uid;
  emailVerificationNeeded = !emailVerified;
  if (emailVerificationNeeded) renderAll();

  // 1. Resolved support tickets
  unsubTickets = onSnapshot(
    query(collection(db, "tickets"), where("uid", "==", uid), where("status", "==", "RESOLVED")),
    snap => {
      if (!isCurrent()) return;
      ticketItems = snap.docs.map(d => {
        const data = d.data();
        return {
          id: d.id,
          type: "ticket_resolved",
          title: `Ticket Resolved: ${data.ticketId || d.id.slice(0, 8)}`,
          body: data.subject || "Your support ticket has been resolved.",
          href: "/support?tab=tickets",
          read: true, // tickets are always shown as read (no mark-read logic needed)
          createdAt: data.createdAt instanceof Timestamp ? data.createdAt.toMillis() : Date.now(),
        } as NotificationItem;
      });
      renderAll();
    },
    () => { if (isCurrent()) console.warn("Support notifications are unavailable."); }
  );

  // 2. Real-time notifications (admin invites, system alerts, global promo announcements)
  unsubNotifications = onSnapshot(
    query(
      collection(db, "notifications"),
      ...(emailVerified
        ? [where("recipientEmail", "in", [email.toLowerCase(), "all"])]
        : [where("recipientEmail", "==", "all")]),
    ),
    snap => {
      if (!isCurrent()) return;
      notifItems = snap.docs.map(d => {
        const data = d.data();
        const isAdminInvite = data.type === "ADMIN_INVITE";
        return {
          id: d.id,
          type: isAdminInvite ? "admin_invite" : "system",
          title: data.title || "Notification",
          body: data.message || "",
          href: isAdminInvite ? "/tool" : "/",
          read: !!data.read,
          createdAt: data.createdAt instanceof Timestamp ? data.createdAt.toMillis() : Date.now(),
        } as NotificationItem;
      });
      renderAll();
    },
    () => { if (isCurrent()) console.warn("Account notifications are unavailable."); }
  );
}

export function stopNotificationListeners() {
  listenerGeneration++;
  unsubTickets?.();
  unsubNotifications?.();
  unsubTickets = null;
  unsubNotifications = null;
  ticketItems = [];
  notifItems = [];
  emailVerificationNeeded = false;
  renderAll();
}

// ─── Legacy bind helper (for Astro pages that use the old API) ─────────────────

export const bindNotificationFetch = (uid: string, email?: string, emailVerified = false) => {
  if (email) {
    startNotificationListeners(uid, email, emailVerified);
  } else {
    stopNotificationListeners();
  }
  // Notification list opens on bell click — listeners already running
};

// Keep old fetchNotificationsOnDemand as a no-op for backwards compat
export const fetchNotificationsOnDemand = async () => {};

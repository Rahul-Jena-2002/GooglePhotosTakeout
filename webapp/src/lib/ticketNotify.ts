import { db } from "../firebase";
import { collection, addDoc, getDocs, serverTimestamp } from "firebase/firestore";
import { getSuperAdminEmail } from "./adminAuth";

export const SUPPORT_EMAIL = "takeoutfix.support@gmail.com";

export interface TicketNotificationPayload {
  ticketId: string;
  userEmail: string;
  userName?: string;
  subject: string;
  message: string;
  ticketDocId?: string;
}

export interface TicketNotifyResult {
  success: boolean;
  recipients: string[];
  emailSent: boolean;
  inAppNotificationsCount: number;
  errors?: string[];
}

/**
 * Retrieves public EmailJS configuration from build-time environment variables.
 */
async function getEmailCredentials(): Promise<{
  serviceId: string;
  templateId: string;
  publicKey: string;
}> {
  const serviceId =
    import.meta.env.VITE_EMAILJS_SERVICE_ID ||
    import.meta.env.PUBLIC_EMAILJS_SERVICE_ID ||
    "";
  const templateId =
    import.meta.env.VITE_EMAILJS_TICKET_TEMPLATE_ID ||
    import.meta.env.PUBLIC_EMAILJS_TICKET_TEMPLATE_ID ||
    import.meta.env.VITE_EMAILJS_TEMPLATE_ID ||
    import.meta.env.PUBLIC_EMAILJS_TEMPLATE_ID ||
    "";
  const publicKey =
    import.meta.env.VITE_EMAILJS_PUBLIC_KEY ||
    import.meta.env.PUBLIC_EMAILJS_PUBLIC_KEY ||
    "";

  return { serviceId, templateId, publicKey };
}

/**
 * Dispatches email and in-app notifications whenever a support ticket is raised:
 * 1. Collects all registered admin emails from Firestore `admins` collection.
 * 2. Appends super admin email (`rahuljena.dev@gmail.com`).
 * 3. Appends `takeoutfix.support@gmail.com` ("and to itself too").
 * 4. Deduplicates into a single target recipient list.
 * 5. Sends emails from `takeoutfix.support@gmail.com` via EmailJS to all recipients.
 * 6. Creates Firestore in-app notifications for admins.
 * 7. Records an audit log entry in `admin_activity`.
 */
export async function notifyAdminsOnTicketRaised(
  payload: TicketNotificationPayload
): Promise<TicketNotifyResult> {
  const { ticketId, userEmail, userName = "Valued Customer", subject, message, ticketDocId } = payload;
  const errors: string[] = [];

  // 1. Gather all admin emails
  const adminEmails: string[] = [];
  try {
    const adminsSnap = await getDocs(collection(db, "admins"));
    adminsSnap.forEach((docSnap) => {
      const data = docSnap.data();
      if (data.email && typeof data.email === "string") {
        adminEmails.push(data.email.trim().toLowerCase());
      }
    });
  } catch {
    console.warn("[TicketNotify] Could not load staff notification recipients.");
  }

  // 2. Add Super Admin and official support email
  const superAdminEmail = getSuperAdminEmail();
  const rawList = [
    SUPPORT_EMAIL.toLowerCase(),
    superAdminEmail.toLowerCase(),
    ...adminEmails,
  ];

  // Deduplicate and filter out empty
  const recipients = Array.from(new Set(rawList.filter((e) => Boolean(e) && e.includes("@"))));

  // 3. Create In-App Notifications for all admin recipients
  let inAppCount = 0;
  await Promise.allSettled(
    recipients.map(async (email) => {
      try {
        await addDoc(collection(db, "notifications"), {
          recipientEmail: email,
          type: "NEW_TICKET",
          title: `New Ticket: ${ticketId}`,
          message: `${userEmail} submitted: "${subject}"`,
          ticketId,
          ticketDocId: ticketDocId || "",
          userEmail,
          read: false,
          createdAt: serverTimestamp(),
          adminLink: "/admin/support",
        });
        inAppCount++;
      } catch {
        console.warn("[TicketNotify] Could not create an in-app ticket notification.");
      }
    })
  );

  // 4. Log to admin_activity (Audit Logs)
  try {
    await addDoc(collection(db, "admin_activity"), {
      actorUid: "ticket_system",
      actorName: "Support",
      actorRole: "USER",
      action: "TICKET_RAISED",
      target: ticketId,
      description: "New support ticket submitted.",
      timestamp: Date.now(),
    });
  } catch {
    console.warn("[TicketNotify] Could not record ticket submission in the audit log.");
  }

  // 5. Send Emails via EmailJS
  let emailSent = false;
  try {
    const { serviceId, templateId, publicKey } = await getEmailCredentials();

    if (!serviceId || !templateId || !publicKey) {
      const missing = [
        !serviceId && "Service ID",
        !templateId && "Template ID",
        !publicKey && "Public Key",
      ]
        .filter(Boolean)
        .join(", ");
      console.info(
        `[TicketNotify] EmailJS not fully configured (missing: ${missing}). ` +
          `Set public EmailJS variables for the webapp build.`
      );
    } else {
      const emailjsModule = await import("@emailjs/browser");
      const emailjs = emailjsModule.default || emailjsModule;

      const adminOrigin =
        typeof window !== "undefined" && window.location?.origin
          ? window.location.origin
          : "https://takeoutfix.com";
      const adminLink = `${adminOrigin}/admin/support`;

      // Send an email to every recipient (all admins + takeoutfix.support@gmail.com itself)
      const sendResults = await Promise.allSettled(
        recipients.map(async (recipientEmail) => {
          const isSupportSelf = recipientEmail === SUPPORT_EMAIL.toLowerCase();
          const recipientName = isSupportSelf
            ? "TakeoutFix Support Desk"
            : recipientEmail.split("@")[0] || "Admin";

          return emailjs.send(
            serviceId,
            templateId,
            {
              from_name: "TakeoutFix Support Desk",
              from_email: SUPPORT_EMAIL,
              reply_to: userEmail,
              to_email: recipientEmail,
              email: recipientEmail, // alias
              recipient: recipientEmail, // alias
              to_name: recipientName,
              name: recipientName, // alias
              ticket_id: ticketId,
              ticketId: ticketId, // alias
              user_email: userEmail,
              user_name: userName,
              subject: `[New Ticket ${ticketId}] ${subject}`,
              ticket_subject: subject,
              message: message,
              ticket_message: message,
              ticket_url: adminLink,
              admin_link: adminLink,
              created_at: new Date().toLocaleString(),
            },
            publicKey
          );
        })
      );

      const successfulSends = sendResults.filter((r) => r.status === "fulfilled");
      if (successfulSends.length > 0) {
        emailSent = true;
        console.log(
          `[TicketNotify] Successfully sent ${successfulSends.length}/${recipients.length} ticket notification emails.`
        );
      }

      sendResults.forEach((res) => {
        if (res.status === "rejected") {
          errors.push("Could not send a ticket notification email.");
        }
      });
      if (errors.length > 0) console.warn("[TicketNotify] Some ticket notification emails could not be sent.");
    }
  } catch {
    console.error("[TicketNotify] Ticket notification email delivery failed.");
    errors.push("Ticket notification email delivery failed.");
  }

  return {
    success: true,
    recipients,
    emailSent,
    inAppNotificationsCount: inAppCount,
    errors: errors.length > 0 ? errors : undefined,
  };
}

/**
 * Dispatches real-time in-app notifications to all team members when a customer posts a follow-up reply.
 */
export async function notifyAdminsOnTicketReply(payload: {
  ticketId: string;
  userEmail: string;
  userName?: string;
  replyMessage: string;
}): Promise<void> {
  const { ticketId, userEmail, userName = "User", replyMessage } = payload;
  const adminEmails: string[] = [];

  try {
    const adminsSnap = await getDocs(collection(db, "admins"));
    adminsSnap.forEach((docSnap) => {
      const data = docSnap.data();
      if (data.email && typeof data.email === "string") {
        adminEmails.push(data.email.trim().toLowerCase());
      }
    });
  } catch {
    console.warn("[TicketNotify] Could not load staff reply notification recipients.");
  }

  const superAdminEmail = getSuperAdminEmail();
  const rawList = [
    SUPPORT_EMAIL.toLowerCase(),
    superAdminEmail.toLowerCase(),
    ...adminEmails,
  ];
  const recipients = Array.from(new Set(rawList.filter((e) => Boolean(e) && e.includes("@"))));

  await Promise.allSettled(
    recipients.map(async (email) => {
      try {
        await addDoc(collection(db, "notifications"), {
          recipientEmail: email,
          type: "TICKET_REPLY",
          title: `Reply on Ticket ${ticketId}`,
          message: `${userName} (${userEmail}): "${replyMessage.slice(0, 100)}${replyMessage.length > 100 ? '...' : ''}"`,
          ticketId,
          userEmail,
          read: false,
          createdAt: Date.now(),
          adminLink: "/admin/support",
          href: "/admin/support",
        });
      } catch {
        console.warn("[TicketNotify] Could not create a ticket reply notification.");
      }
    })
  );
}

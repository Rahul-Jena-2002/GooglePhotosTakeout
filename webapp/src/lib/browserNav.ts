export const initMobileMenu = () => {
  const hamburgerBtn = document.getElementById("hamburger-btn");
  const mobileMenu = document.getElementById("mobile-menu");

  if (hamburgerBtn && mobileMenu) {
    const newBtn = hamburgerBtn.cloneNode(true) as HTMLButtonElement;
    hamburgerBtn.parentNode?.replaceChild(newBtn, hamburgerBtn);
    const hamburgerIcon = newBtn.querySelector("#hamburger-icon");
    const closeIcon = newBtn.querySelector("#close-icon");
    const setOpen = (open: boolean) => {
      mobileMenu.classList.toggle("hidden", !open);
      hamburgerIcon?.classList.toggle("hidden", open);
      closeIcon?.classList.toggle("hidden", !open);
      newBtn.setAttribute("aria-expanded", String(open));
    };
    setOpen(false);
    newBtn.addEventListener("click", () => setOpen(mobileMenu.classList.contains("hidden")));
    const closeOnEscape = (event: KeyboardEvent) => {
      if (event.key === "Escape" && !mobileMenu.classList.contains("hidden")) {
        setOpen(false);
        newBtn.focus();
      }
    };
    newBtn.onkeydown = closeOnEscape;
    mobileMenu.onkeydown = closeOnEscape;
  }
};

export const highlightActiveLinks = () => {
  const path = window.location.pathname.replace(/\/$/, "") || "/";
  const navLinks = document.querySelectorAll(".nav-link");
  const mobileLinks = document.querySelectorAll(".mobile-nav-link");
  const desktopLoggedInLinks = [
    document.getElementById("desktop-dashboard-link"),
    document.getElementById("desktop-tool-link"),
    document.getElementById("desktop-admin-link"),
  ].filter(Boolean);

  const mobileLoggedInLinks = [
    document.getElementById("mobile-dashboard-link"),
    document.getElementById("mobile-tool-link"),
    document.getElementById("mobile-admin-link"),
  ].filter(Boolean);

  navLinks.forEach((link: any) => {
    const href = (link.getAttribute("href") || "").replace(/\/$/, "") || "/";
    const isGuidesMatch = href === "/guides" && (path === "/guides" || path.startsWith("/guides/") || path === "/restore-data");
    const isActive = isGuidesMatch || (href === "/" ? path === "/" : (path === href || path.startsWith(href + "/")));
    if (isActive) {
      link.classList.add("active", "text-[#8170CC]", "font-bold");
      link.classList.remove("text-purple-600", "dark:text-purple-400", "text-zinc-600", "dark:text-zinc-400", "text-zinc-400", "text-white", "text-zinc-900");
    } else {
      link.classList.remove("active", "text-[#8170CC]", "text-purple-600", "dark:text-purple-400", "font-bold");
      link.classList.add("text-zinc-600", "dark:text-zinc-400");
    }
  });

  mobileLinks.forEach((link: any) => {
    const href = (link.getAttribute("href") || "").replace(/\/$/, "") || "/";
    const isGuidesMatch = href === "/guides" && (path === "/guides" || path.startsWith("/guides/") || path === "/restore-data");
    const isActive = isGuidesMatch || (href === "/" ? path === "/" : (path === href || path.startsWith(href + "/")));
    if (isActive) {
      link.setAttribute("aria-current", "page");
      link.classList.add("active", "text-[#8170CC]", "font-bold", "bg-[#8170CC]/10", "dark:bg-[#8170CC]/15");
      link.classList.remove("text-purple-600", "dark:text-purple-400", "text-white/70", "text-zinc-700", "text-indigo-600", "dark:text-indigo-400", "bg-zinc-100", "dark:bg-white/5");
    } else {
      link.removeAttribute("aria-current");
      link.classList.remove("active", "text-[#8170CC]", "text-purple-600", "dark:text-purple-400", "font-bold", "bg-[#8170CC]/10", "dark:bg-[#8170CC]/15", "bg-purple-500/10", "dark:bg-purple-500/15");
      link.classList.add("text-zinc-700", "dark:text-white/70");
    }
  });

  desktopLoggedInLinks.forEach((link: any) => {
    const href = (link.getAttribute("href") || "").replace(/\/$/, "") || "/";
    const isActive = href === "/" ? path === "/" : (path === href || path.startsWith(href + "/"));
    if (isActive) {
      link.classList.add("active", "text-[#8170CC]", "font-bold");
      link.classList.remove("text-purple-600", "dark:text-purple-400", "text-zinc-600", "dark:text-zinc-400", "text-zinc-400", "text-white", "text-zinc-900");
    } else {
      link.classList.remove("active", "text-[#8170CC]", "text-purple-600", "dark:text-purple-400", "font-bold");
      link.classList.add("text-zinc-600", "dark:text-zinc-400");
    }
  });

  mobileLoggedInLinks.forEach((link: any) => {
    const href = (link.getAttribute("href") || "").replace(/\/$/, "") || "/";
    const isActive = href === "/" ? path === "/" : (path === href || path.startsWith(href + "/"));
    if (isActive) {
      link.classList.add("active", "text-[#8170CC]", "font-bold", "bg-[#8170CC]/10", "dark:bg-[#8170CC]/15");
      link.classList.remove("text-purple-600", "dark:text-purple-400", "text-white/70", "text-zinc-700", "text-indigo-600", "dark:text-indigo-400", "bg-zinc-100", "dark:bg-white/5");
    } else {
      link.classList.remove("active", "text-[#8170CC]", "text-purple-600", "dark:text-purple-400", "font-bold", "bg-[#8170CC]/10", "dark:bg-[#8170CC]/15", "bg-purple-500/10", "dark:bg-purple-500/15");
      link.classList.add("text-zinc-700", "dark:text-white/70");
    }
  });
};

let navDropdownListeners: AbortController | undefined;

export const setupNavDropdowns = () => {
  navDropdownListeners?.abort();
  navDropdownListeners = new AbortController();
  const { signal } = navDropdownListeners;
  const dropdowns = [
    { trigger: document.getElementById("profile-trigger-btn"), panel: document.getElementById("profile-dropdown") },
    { trigger: document.getElementById("notification-btn"), panel: document.getElementById("notification-dropdown") },
  ];
  const close = (trigger: HTMLElement | null, panel: HTMLElement | null) => {
    panel?.classList.add("hidden");
    trigger?.setAttribute("aria-expanded", "false");
  };
  const closeAll = () => {
    for (const { trigger, panel } of dropdowns) close(trigger, panel);
  };

  for (const { trigger, panel } of dropdowns) {
    if (!trigger || !panel) continue;
    trigger.addEventListener("click", event => {
      event.stopPropagation();
      const shouldOpen = panel.classList.contains("hidden");
      closeAll();
      if (shouldOpen) {
        panel.classList.remove("hidden");
        trigger.setAttribute("aria-expanded", "true");
      }
    }, { signal });
    const closeOnEscape = (event: KeyboardEvent) => {
      if (event.key !== "Escape" || panel.classList.contains("hidden")) return;
      event.preventDefault();
      close(trigger, panel);
      trigger.focus();
    };
    trigger.addEventListener("keydown", closeOnEscape, { signal });
    panel.addEventListener("keydown", closeOnEscape, { signal });
  }

  document.addEventListener("click", event => {
    if (!dropdowns.some(({ panel }) => panel && event.composedPath().includes(panel))) closeAll();
  }, { signal });
};

type BrowserTheme = "light" | "dark";

export const getBrowserTheme = (): BrowserTheme =>
  typeof document !== "undefined" && document.documentElement.classList.contains("dark") ? "dark" : "light";

export const initTheme = (theme = getBrowserTheme()) => {
  const root = document.documentElement;
  
  if (theme === 'light') {
    root.classList.add("light");
    root.classList.remove("dark");
  } else {
    root.classList.add("dark");
    root.classList.remove("light");
  }

  const sunIcon = document.getElementById("theme-sun-icon");
  const moonIcon = document.getElementById("theme-moon-icon");
  const mobileText = document.getElementById("mobile-theme-text");
  const mobileSun = document.querySelector(".theme-sun-svg");
  const mobileMoon = document.querySelector(".theme-moon-svg");

  if (theme === 'light') {
    sunIcon?.classList.remove("hidden");
    moonIcon?.classList.add("hidden");
    if (mobileText) mobileText.textContent = "Light Mode";
    mobileSun?.classList.remove("hidden");
    mobileMoon?.classList.add("hidden");
  } else {
    sunIcon?.classList.add("hidden");
    moonIcon?.classList.remove("hidden");
    if (mobileText) mobileText.textContent = "Dark Mode";
    mobileSun?.classList.add("hidden");
    mobileMoon?.classList.remove("hidden");
  }
};

export const setBrowserTheme = (theme: BrowserTheme) => {
  initTheme(theme);
  try {
    localStorage.setItem("takeoutfix_theme", theme);
  } catch {
    // Keep the selected theme on the current document when persistence is unavailable.
  }
  window.dispatchEvent(new CustomEvent("takeoutfix-theme-changed", { detail: theme }));
};

export const setupThemeEvents = () => {
  const toggleBtn = document.getElementById("theme-toggle-btn");
  const mobileToggleBtn = document.getElementById("mobile-theme-toggle-btn");

  const handleThemeToggle = () => {
    setBrowserTheme(getBrowserTheme() === "light" ? "dark" : "light");
  };

  if (toggleBtn) {
    toggleBtn.onclick = handleThemeToggle;
  }
  if (mobileToggleBtn) {
    mobileToggleBtn.onclick = handleThemeToggle;
  }
};


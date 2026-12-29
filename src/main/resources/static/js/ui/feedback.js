import { describeRuleTriggered } from "../domain.js";
import { el } from "./dom.js";

export function createBannerController({ banner, bannerContent, bannerDismiss }) {
  let bannerTimer = null;

  function dismiss() {
    if (bannerTimer) {
      clearTimeout(bannerTimer);
      bannerTimer = null;
    }
    banner.classList.add("hidden");
  }

  function notify(message, type = "ok", options = {}) {
    bannerContent.replaceChildren(el("span", { text: message }));

    if (options.ruleTriggered) {
      const desc = describeRuleTriggered(options.ruleTriggered);
      bannerContent.append(el("span", { class: "code-hint", text: `Regra: ${desc.label} (${desc.code})` }));
    }

    banner.className = `banner ${type}`;
    banner.setAttribute("role", type === "error" ? "alert" : "status");
    banner.setAttribute("aria-live", type === "error" ? "assertive" : "polite");

    if (bannerTimer) {
      clearTimeout(bannerTimer);
      bannerTimer = null;
    }
    // Errors stay visible until explicitly dismissed by the user.
    if (type !== "error") {
      bannerTimer = setTimeout(dismiss, 5000);
    }
  }

  if (bannerDismiss) {
    bannerDismiss.addEventListener("click", dismiss);
  }

  return { notify, dismiss };
}

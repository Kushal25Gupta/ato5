import { useEffect, useState } from "react";
import { Moon, Sun } from "lucide-react";

export function Appearance() {
  const [dark, setDark] = useState(
    () => document.documentElement.dataset.theme === "dark",
  );
  function apply(night: boolean) {
    document.documentElement.dataset.theme = night ? "dark" : "light";
    document
      .querySelector('meta[name="theme-color"]')
      ?.setAttribute("content", night ? "#101d34" : "#fff4d5");
    setDark(night);
  }
  useEffect(() => {
    const system = matchMedia("(prefers-color-scheme: dark)");
    const follow = () => {
      if (!document.documentElement.dataset.manual) apply(system.matches);
    };
    system.addEventListener("change", follow);
    return () => system.removeEventListener("change", follow);
  }, []);
  function choose(night: boolean) {
    document.documentElement.dataset.manual = "true";
    apply(night);
    try {
      localStorage.setItem("ato5.theme", night ? "dark" : "light");
    } catch {
      /* Storage can be disabled. */
    }
  }
  return (
    <div className="appearance" role="group" aria-label="Appearance">
      <button
        aria-label="Light mode"
        title="Light mode"
        aria-pressed={!dark}
        onClick={() => choose(false)}
      >
        <Sun />
      </button>
      <button
        aria-label="Dark mode"
        title="Dark mode"
        aria-pressed={dark}
        onClick={() => choose(true)}
      >
        <Moon />
      </button>
    </div>
  );
}

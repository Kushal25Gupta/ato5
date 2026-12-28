import { useEffect, useId, useRef, useState, type ReactNode } from "react";
import {
  Check,
  ChevronDown,
  Globe,
  MapPin,
  Search,
  TrainFront,
  X,
} from "lucide-react";

type Choice = { id: string; name: string; zone?: string; imported?: boolean };

/** Searchable popover on desktop, a native modal sheet on narrow screens. */
export function RoutePicker({
  title,
  value,
  items,
  update,
  icon,
  exclude,
}: {
  title: string;
  value: string;
  items: Choice[];
  update: (value: string) => void;
  icon: ReactNode;
  exclude?: string;
}) {
  const trigger = useRef<HTMLButtonElement>(null);
  const menu = useRef<HTMLDialogElement>(null);
  const search = useRef<HTMLInputElement>(null);
  const id = useId();
  const [filter, setFilter] = useState("");
  const [limit, setLimit] = useState(150);
  const selected = items.find((item) => item.id === value);
  const city = title === "City";
  const fixed = !city && items.length === 1;
  const [open, setOpen] = useState(false);
  const [highlight, setHighlight] = useState(-1);
  const term = filter.trim().toLocaleLowerCase();
  const matches = open
    ? items.filter((item) => item.name.toLocaleLowerCase().includes(term))
    : [];
  const visible = matches.slice(0, limit);
  function position() {
    const box = trigger.current!.getBoundingClientRect();
    const dialog = menu.current!;
    const width = Math.min(368, innerWidth - 28);
    const above =
      box.top > innerHeight - box.bottom && innerHeight - box.bottom < 370;
    const space = above ? box.top : innerHeight - box.bottom;
    const anchored = space > 280;
    dialog.style.setProperty(
      "--picker-left",
      `${Math.max(14, Math.min(box.left, innerWidth - width - 14))}px`,
    );
    dialog.style.setProperty(
      "--picker-y",
      `${anchored ? (above ? innerHeight - box.top : box.bottom) + 8 : 16}px`,
    );
    dialog.style.setProperty(
      "--picker-room",
      `${(anchored ? space : innerHeight) - 32}px`,
    );
    dialog.dataset.above = String(above);
  }
  useEffect(() => {
    if (!open) return;
    const dialog = menu.current!;
    position();
    dialog.showModal();
    search.current?.focus({ preventScroll: true });
    window.addEventListener("resize", position);
    return () => {
      window.removeEventListener("resize", position);
      dialog.close();
    };
  }, [open]);
  function dismiss() {
    menu.current?.close();
    setOpen(false);
    setFilter("");
    setHighlight(-1);
    setLimit(150);
    trigger.current?.focus({ preventScroll: true });
  }
  function pick(item: Choice) {
    if (item.id === exclude) return;
    dismiss();
    if (value !== item.id) update(item.id);
  }
  function arrow(step: number) {
    if (!visible.length) return;
    let n = highlight;
    for (let i = 0; i < visible.length; i++) {
      n =
        n < 0 && step < 0
          ? visible.length - 1
          : (n + step + visible.length) % visible.length;
      if (visible[n].id !== exclude) break;
    }
    setHighlight(n);
    document.getElementById(`${id}-${n}`)?.scrollIntoView({ block: "nearest" });
  }
  return (
    <>
      <button
        className="field routeField"
        type="button"
        ref={trigger}
        data-picker={title}
        data-value={value}
        aria-haspopup="dialog"
        aria-expanded={open}
        disabled={fixed}
        onClick={() => setOpen(true)}
      >
        <span className="round">{icon}</span>
        <span className="fieldBody">
          <small>{title}</small>
          <strong dir="auto">{selected?.name}</strong>
        </span>
        {!fixed && <ChevronDown aria-hidden="true" />}
      </button>
      {open && (
        <dialog
          ref={menu}
          className="routeMenu"
          aria-labelledby={`${id}-title`}
          onCancel={(e) => {
            e.preventDefault();
            dismiss();
          }}
          onClick={(e) => {
            if (e.target === e.currentTarget) dismiss();
          }}
        >
          <div className="pickerInner">
            <div className="spread">
              <h2 id={`${id}-title`}>
                {city
                  ? "Choose a city"
                  : title === "From"
                    ? "Leaving from"
                    : "Going to"}
              </h2>
              <button
                className="roundClose"
                aria-label="Close picker"
                onClick={dismiss}
              >
                <X />
              </button>
            </div>
            <label className="filterBox">
              <Search aria-hidden="true" />
              <input
                ref={search}
                type="search"
                autoComplete="off"
                value={filter}
                role="combobox"
                aria-controls={id}
                aria-expanded="true"
                aria-autocomplete="list"
                aria-activedescendant={
                  highlight >= 0 ? `${id}-${highlight}` : undefined
                }
                aria-label={city ? "Search cities" : "Search stations"}
                placeholder={city ? "Find a city" : "Search stations"}
                onChange={(e) => {
                  setFilter(e.target.value);
                  setLimit(150);
                  setHighlight(-1);
                }}
                onKeyDown={(e) => {
                  if (e.nativeEvent.isComposing) return;
                  if (e.key === "Escape") {
                    e.preventDefault();
                    dismiss();
                    return;
                  }
                  if (e.key === "ArrowDown" || e.key === "ArrowUp") {
                    e.preventDefault();
                    arrow(e.key === "ArrowDown" ? 1 : -1);
                  }
                  if (e.key === "Enter") {
                    // Closing restores focus to the trigger. Don't activate it again on Enter.
                    e.preventDefault();
                    const item =
                      visible[highlight] ??
                      visible.find((i) => i.id !== exclude);
                    if (item) pick(item);
                  }
                }}
              />
            </label>
            <div
              id={id}
              className="pickerRows"
              role="listbox"
              aria-labelledby={`${id}-title`}
            >
              {visible.map((item, i) => (
                <button
                  type="button"
                  key={item.id}
                  id={`${id}-${i}`}
                  role="option"
                  tabIndex={-1}
                  aria-selected={item.id === value}
                  data-value={item.id}
                  data-highlight={i === highlight}
                  disabled={exclude === item.id}
                  onMouseDown={(e) => e.preventDefault()}
                  onClick={() => pick(item)}
                >
                  {city ? (
                    <Globe />
                  ) : title === "From" ? (
                    <TrainFront />
                  ) : (
                    <MapPin />
                  )}
                  <span>
                    <b dir="auto">{item.name}</b>
                    {city && (
                      <small>
                        {item.id === "demo"
                          ? "Fictional timetable"
                          : item.imported
                            ? "Imported timetable"
                            : item.id === "delhi"
                              ? "Archived timetable"
                              : item.zone?.replaceAll("_", " ")}
                      </small>
                    )}
                  </span>
                  {item.id === value && <Check aria-hidden="true" />}
                </button>
              ))}
            </div>
            {!matches.length && (
              <p role="status">
                {city
                  ? "Not listed? Open Advanced to build a custom schedule."
                  : "No matching stations."}
              </p>
            )}
            {matches.length > limit && (
              <button onClick={() => setLimit(limit + 150)}>
                Show more stations
              </button>
            )}
          </div>
        </dialog>
      )}
    </>
  );
}

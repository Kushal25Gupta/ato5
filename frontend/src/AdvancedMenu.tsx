import { useEffect, useId, useRef, useState } from "react";
import { ChevronDown, Compass, Globe, Sparkles, Upload, X } from "lucide-react";
import type { PanelMode } from "./LocationPanel";

/** Consolidates map/address, custom schedules, and GTFS import into one Advanced popover. */
export function AdvancedMenu({
  supportsCoords,
  onOpen,
  onWorld,
}: {
  supportsCoords: boolean;
  onOpen: (mode: PanelMode) => void;
  onWorld?: () => void;
}) {
  const trigger = useRef<HTMLButtonElement>(null);
  const menu = useRef<HTMLDialogElement>(null);
  const id = useId();
  const [open, setOpen] = useState(false);

  function position() {
    const box = trigger.current!.getBoundingClientRect();
    const dialog = menu.current!;
    const width = Math.min(340, innerWidth - 28);
    const above =
      box.top > innerHeight - box.bottom && innerHeight - box.bottom < 280;
    const space = above ? box.top : innerHeight - box.bottom;
    const anchored = space > 220;
    dialog.style.setProperty(
      "--picker-left",
      `${Math.max(14, Math.min(box.right - width, innerWidth - width - 14))}px`,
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
    window.addEventListener("resize", position);
    return () => {
      window.removeEventListener("resize", position);
      dialog.close();
    };
  }, [open]);

  function dismiss() {
    menu.current?.close();
    setOpen(false);
    trigger.current?.focus({ preventScroll: true });
  }

  function choose(mode: PanelMode) {
    menu.current?.close();
    setOpen(false);
    onOpen(mode);
  }

  return (
    <>
      <button
        ref={trigger}
        type="button"
        className="advancedTrigger"
        aria-haspopup="dialog"
        aria-expanded={open}
        onClick={() => setOpen(true)}
      >
        Advanced
        <ChevronDown aria-hidden="true" />
      </button>
      {open && (
        <dialog
          ref={menu}
          className="routeMenu advancedMenu"
          aria-labelledby={id}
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
              <h2 id={id}>Advanced</h2>
              <button
                type="button"
                className="roundClose"
                aria-label="Close advanced menu"
                onClick={dismiss}
              >
                <X />
              </button>
            </div>
            <div className="pickerRows advancedRows">
              {onWorld && (
                <button
                  type="button"
                  onClick={() => {
                    menu.current?.close();
                    setOpen(false);
                    onWorld();
                  }}
                >
                  <Sparkles />
                  <span>
                    <b>Bus &amp; train schedules</b>
                    <small>Search places and compare transit with a cab</small>
                  </span>
                </button>
              )}
              {supportsCoords && (
                <button
                  type="button"
                  aria-haspopup="dialog"
                  onClick={() => choose("coords")}
                >
                  <Compass />
                  <span>
                    <b>Map &amp; address</b>
                    <small>Snap to stops by address, pin, or coordinates</small>
                  </span>
                </button>
              )}
              <button
                type="button"
                aria-haspopup="dialog"
                onClick={() => choose("custom")}
              >
                <Globe />
                <span>
                  <b>Any city · Custom schedule</b>
                  <small>Simulate your own cab, shuttle, or bus times</small>
                </span>
              </button>
              <button
                type="button"
                aria-haspopup="dialog"
                onClick={() => choose("gtfs")}
              >
                <Upload />
                <span>
                  <b>Import GTFS</b>
                  <small>Load any local GTFS .zip timetable</small>
                </span>
              </button>
            </div>
          </div>
        </dialog>
      )}
    </>
  );
}

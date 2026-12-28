import { useRef, type ReactNode } from "react";
import { ArrowUp, Layers, Globe2, X } from "lucide-react";
import { CityCoverage } from "./Coverage";
import { clock, duration, type Receipt } from "./model";

function Info({
  title,
  icon,
  children,
}: {
  title: string;
  icon: ReactNode;
  children: ReactNode;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  return (
    <>
      <button
        onClick={() => dialog.current?.showModal()}
        aria-haspopup="dialog"
      >
        {icon}
        {title}
      </button>
      <dialog
        aria-label={title}
        ref={dialog}
        onClick={(e) => {
          if (e.target === e.currentTarget) dialog.current?.close();
        }}
      >
        <div className="infoPanel">
          <div className="spread">
            <h2>{title}</h2>
            <button aria-label="Close" onClick={() => dialog.current?.close()}>
              <X />
            </button>
          </div>
          {children}
        </div>
      </dialog>
    </>
  );
}
function Sources({ result }: { result: Receipt }) {
  return (
    <>
      <p>
        {result.mode === "scheduled"
          ? "Walking times follow the preset and selected settings. This is a schedule experiment, not live travel advice."
          : result.mode === "custom"
            ? "Your schedule and walking estimates, not live transit data."
            : "Sample town timetable, not real transit data."}{" "}
        {result.zone} · cutoff {clock(result.cutoff)} · {result.policy} ·{" "}
        {result.solver}
      </p>
      <p>
        Walk in {duration(result.accessSeconds)} · Change{" "}
        {duration(result.transferSeconds)}
        {result.city === "delhi" && " + 5 min at Rajiv Chowk"} · Walk out{" "}
        {duration(result.egressSeconds)}.{" "}
        {result.city === "nyc" &&
          "Penn and Grand Central subway walks are 5 and 10 minutes total respectively."}
      </p>
      {result.sources.map((s) => (
        <p key={s.name}>
          {s.name} · {s.version} · SHA-256: {s.digest}
        </p>
      ))}
    </>
  );
}
export function Footer({ result }: { result?: Receipt }) {
  return (
    <footer>
      <div className="wrap foot">
        <div className="brand">
          <img src="/clock.svg" alt="" />
          ato5<span>.</span>
        </div>
        <div className="footLinks">
          <Info title="Schedule sources & assumptions" icon={<Layers />}>
            {result ? (
              <Sources result={result} />
            ) : (
              <p>Select an available journey to see its sources.</p>
            )}
          </Info>
          <Info title="City coverage & limitations" icon={<Globe2 />}>
            <CityCoverage />
          </Info>
        </div>
        <a href="#top" aria-label="Back to top" title="Back to top">
          <ArrowUp />
        </a>
      </div>
    </footer>
  );
}

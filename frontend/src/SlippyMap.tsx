import {
  memo,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
} from "react";
import { LocateFixed, Minus, Plus } from "lucide-react";
import type { Station } from "./model";

export type MapPin = { lat: number; lon: number };
type XY = { x: number; y: number };
type View = XY & { zoom: number };
const TILE = 256;
const scale = (z: number) => TILE * 2 ** z;
const wrap = (v: number) => v - Math.floor(v);
const clamp = (v: number) => Math.max(0, Math.min(1, v));
// Normalized Web Mercator: 1 unit spans the whole world at any zoom.
export function project(pin: MapPin): XY {
  const latitude = Math.max(-85.05112878, Math.min(85.05112878, pin.lat));
  return {
    x: wrap((pin.lon + 180) / 360),
    y: clamp(
      (1 - Math.asinh(Math.tan((latitude * Math.PI) / 180)) / Math.PI) / 2,
    ),
  };
}
export function unproject(point: XY): MapPin {
  return {
    lon: wrap(point.x) * 360 - 180,
    lat:
      (180 / Math.PI) *
      Math.atan(Math.sinh(Math.PI * (1 - 2 * clamp(point.y)))),
  };
}
function delta(x: number) {
  return x - Math.round(x);
}
export function fit(a: XY, b: XY, w: number, h: number): View {
  const dx = delta(b.x - a.x),
    dy = b.y - a.y;
  const maxScale = Math.min(
    Math.max(64, w - 132) / Math.abs(dx),
    Math.max(64, h - 128) / Math.abs(dy),
  );
  return {
    x: wrap(a.x + dx / 2),
    y: a.y + dy / 2,
    zoom: Math.max(0, Math.min(16, Math.floor(Math.log2(maxScale / TILE)))),
  };
}
const noStops: Station[] = [];
const number = new Intl.NumberFormat(undefined, { maximumFractionDigits: 4 });
const meters = new Intl.NumberFormat(undefined, {
  style: "unit",
  unit: "meter",
});
const km = new Intl.NumberFormat(undefined, {
  style: "unit",
  unit: "kilometer",
  maximumFractionDigits: 1,
});

/** Render only visible tiles, at their real size. Drag the layer, not the React tree. */
export const SlippyMap = memo(function SlippyMap({
  from,
  to,
  center,
  target,
  stations = noStops,
  onPick,
}: {
  from: MapPin | null;
  to: MapPin | null;
  center: MapPin;
  target: "origin" | "destination";
  stations?: Station[];
  onPick: (point: MapPin, station?: Station) => void;
}) {
  const box = useRef<HTMLDivElement>(null);
  const layer = useRef<HTMLDivElement>(null);
  const drag = useRef<{ start: XY; id: number; moved: boolean } | null>(null);
  const [size, setSize] = useState({ w: 0, h: 0 });
  const { w, h } = size;
  useLayoutEffect(() => {
    const node = box.current!;
    const observer = new ResizeObserver(() =>
      setSize({ w: node.clientWidth, h: node.clientHeight }),
    );
    observer.observe(node);
    return () => observer.disconnect();
  }, []);
  const a = project(from ?? to ?? center),
    b = project(to ?? from ?? center);
  const [manual, setManual] = useState<View | null>(null);
  const auto =
    from && to ? fit(a, b, w, h) : { ...a, zoom: from || to ? 14 : 10 };
  const view = manual ?? auto;
  // Only move the camera for an external location change, never during pointer movement.
  useEffect(() => {
    setManual(null);
  }, [a.x, a.y, b.x, b.y]);
  const { x, y, zoom } = view;
  const pixels = scale(zoom);
  const offset = (p: XY) => ({
    x: delta(p.x - x) * pixels + w / 2,
    y: (p.y - y) * pixels + h / 2,
  });
  const first = offset(a),
    last = offset(b);
  const originX = x * pixels - w / 2,
    originY = y * pixels - h / 2;
  const tiles = [];
  const [offline, setOffline] = useState(false);
  for (
    let i = Math.floor(originX / TILE);
    w > 0 && i * TILE < originX + w;
    i++
  ) {
    for (
      let j = Math.max(0, Math.floor(originY / TILE));
      j * TILE < originY + h && j < 2 ** zoom;
      j++
    ) {
      const col = (i + 2 ** zoom * 4) % 2 ** zoom;
      tiles.push(
        <img
          key={`${zoom}/${i}/${j}`}
          src={`https://tile.openstreetmap.org/${zoom}/${col}/${j}.png`}
          alt=""
          draggable={false}
          decoding="async"
          onLoad={() => setOffline(false)}
          onError={(e) => {
            e.currentTarget.hidden = true;
            setOffline(true);
          }}
          style={{
            left: i * TILE - Math.round(originX),
            top: j * TILE - Math.round(originY),
          }}
        />,
      );
    }
  }
  const stops = useMemo(
    () =>
      stations.flatMap((st) =>
        st.lat != null && st.lon != null
          ? [{ st, p: project({ lat: st.lat, lon: st.lon }) }]
          : [],
      ),
    [stations],
  );
  const markers = useMemo(() => {
    const occupied = new Set<string>();
    const out = [];
    for (const { st, p } of stops) {
      if (st.role !== "both" && st.role !== target) continue;
      const left = delta(p.x - x) * pixels + w / 2,
        top = (p.y - y) * pixels + h / 2;
      if (left < 4 || left > w - 4 || top < 8 || top > h - 8) continue;
      const cell = `${Math.floor(left / 27)}-${Math.floor(top / 27)}`;
      if (occupied.has(cell)) continue;
      occupied.add(cell);
      out.push({ st, left, top });
    }
    return out;
  }, [stops, target, x, y, w, h, pixels]);
  const mid = unproject(view);
  const mpp = (Math.cos((mid.lat * Math.PI) / 180) * 40075016.686) / pixels;
  const scaleMeters = 10 ** Math.floor(Math.log10(76 * mpp));
  const bar =
    scaleMeters *
    (scaleMeters * 5 <= 76 * mpp ? 5 : scaleMeters * 2 <= 76 * mpp ? 2 : 1);
  const zoomBy = (step: number) =>
    setManual({ ...view, zoom: Math.max(0, Math.min(18, zoom + step)) });
  function pan(dx: number, dy: number) {
    setManual({ zoom, x: wrap(x + dx / pixels), y: clamp(y + dy / pixels) });
  }
  function resetDrag() {
    drag.current = null;
    if (layer.current) layer.current.style.transform = "";
  }
  function pin(p: XY, label: string) {
    return (
      <span
        className={`mapMarker marker${label}`}
        style={{ left: p.x, top: p.y }}
        aria-hidden="true"
      >
        <b>{label}</b>
      </span>
    );
  }
  return (
    <div className="mapShell">
      <div className="mapCanvas" ref={box}>
        <div ref={layer} className="mapLayer">
          {tiles}
          {from && to && (
            <svg className="mapSvg" aria-hidden="true" width={w} height={h}>
              <line x1={first.x} y1={first.y} x2={last.x} y2={last.y} />
            </svg>
          )}
          <button
            type="button"
            className="mapPick"
            aria-label={`Place ${target} pin. Use arrows to pan and Enter to place at center.`}
            onKeyDown={(e) => {
              const step = 64;
              switch (e.key) {
                case "ArrowLeft":
                  pan(-step, 0);
                  break;
                case "ArrowRight":
                  pan(step, 0);
                  break;
                case "ArrowUp":
                  pan(0, -step);
                  break;
                case "ArrowDown":
                  pan(0, step);
                  break;
                default:
                  return;
              }
              e.preventDefault();
            }}
            onClick={(e) => {
              if (e.detail === 0) onPick(mid);
            }}
            onPointerDown={(e) => {
              if (!e.isPrimary || e.button !== 0) return;
              e.currentTarget.setPointerCapture(e.pointerId);
              drag.current = {
                id: e.pointerId,
                start: { x: e.clientX, y: e.clientY },
                moved: false,
              };
            }}
            onPointerMove={(e) => {
              const d = drag.current;
              if (!d || e.pointerId !== d.id) return;
              const dx = e.clientX - d.start.x,
                dy = e.clientY - d.start.y;
              if (!d.moved && Math.hypot(dx, dy) < 5) return;
              d.moved = true;
              layer.current!.style.transform = `translate3d(${dx}px,${dy}px,0)`;
            }}
            onPointerCancel={resetDrag}
            onLostPointerCapture={resetDrag}
            onPointerUp={(e) => {
              const d = drag.current;
              if (!d || d.id !== e.pointerId) return;
              resetDrag();
              if (d.moved) {
                pan(d.start.x - e.clientX, d.start.y - e.clientY);
                return;
              }
              const rect = box.current!.getBoundingClientRect();
              onPick(
                unproject({
                  x: (originX + e.clientX - rect.left) / pixels,
                  y: (originY + e.clientY - rect.top) / pixels,
                }),
              );
            }}
          />
          {markers.map(({ st, left, top }) => (
            <button
              type="button"
              key={st.id}
              className="mapStop"
              tabIndex={-1}
              aria-label={st.name}
              title={st.name}
              style={{ left, top }}
              onClick={() => onPick({ lat: st.lat!, lon: st.lon! }, st)}
            />
          ))}
          {from && pin(first, "A")}
          {to && pin(last, "B")}
        </div>
        <div className="mapZoom">
          <button
            type="button"
            aria-label="Zoom in"
            disabled={zoom === 18}
            onClick={() => zoomBy(1)}
          >
            <Plus />
          </button>
          <button
            type="button"
            aria-label="Zoom out"
            disabled={zoom === 0}
            onClick={() => zoomBy(-1)}
          >
            <Minus />
          </button>
          <button
            type="button"
            aria-label="Fit route"
            onClick={() => setManual(null)}
          >
            <LocateFixed />
          </button>
        </div>
        <span className="north" aria-hidden="true">
          N
        </span>
        <span className="mapScale" style={{ width: bar / mpp }}>
          {bar >= 1000 ? km.format(bar / 1000) : meters.format(bar)}
        </span>
        <a
          className="mapCredit"
          href="https://www.openstreetmap.org/copyright"
          target="_blank"
          rel="noreferrer"
        >
          © OpenStreetMap contributors
        </a>
      </div>
      <div className="mapCaption">
        <span>
          {target === "origin" ? "Tap to set start" : "Tap to set destination"}
        </span>
        <span>
          {offline
            ? "Street tiles offline"
            : `${number.format(mid.lat)}, ${number.format(mid.lon)}`}
        </span>
      </div>
    </div>
  );
});

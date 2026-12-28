import { useEffect, useState } from "react";
import { request, type Coverage } from "./model";

export function CoverageList({ cities }: { cities: Coverage[] }) {
  return (
    <dl className="coverage">
      {cities.map((city) => (
        <div key={city.id}>
          <dt>
            <strong>{city.name}</strong> · {city.status} ·{" "}
            {city.replay ? "Replay available" : "No replay"}
          </dt>
          <dd>{city.note}</dd>
        </div>
      ))}
    </dl>
  );
}

// A coverage lookup failure must not prevent a simulation.
export function CityCoverage() {
  const [cities, setCities] = useState<Coverage[]>();
  const [failed, setFailed] = useState(false);
  useEffect(() => {
    const controller = new AbortController();
    request<Coverage[]>("coverage", controller.signal)
      .then((items) => {
        if (!controller.signal.aborted) setCities(items);
      })
      .catch(() => {
        if (!controller.signal.aborted) setFailed(true);
      });
    return () => controller.abort();
  }, []);
  return cities ? (
    <CoverageList cities={cities} />
  ) : (
    <p role="status">
      {failed ? "Could not load city coverage." : "Loading city coverage…"}
    </p>
  );
}

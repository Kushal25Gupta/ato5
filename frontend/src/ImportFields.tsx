import { FileArchive } from "lucide-react";
import { useState } from "react";
export function ImportFields({
  file,
  setFile,
}: {
  file: File | null;
  setFile: (file: File | null) => void;
}) {
  const [drag, setDrag] = useState(false);
  return (
    <div className="importFields">
      <label
        className="fileDrop"
        data-drag={drag}
        onDragOver={(e) => {
          e.preventDefault();
          setDrag(true);
        }}
        onDragLeave={() => setDrag(false)}
        onDrop={(e) => {
          e.preventDefault();
          setDrag(false);
          setFile(e.dataTransfer.files[0] ?? null);
        }}
      >
        <FileArchive aria-hidden="true" />
        <strong>{file ? file.name : "Choose a GTFS archive"}</strong>
        <span>
          {file
            ? "Choose a different file"
            : "Drop a .zip here or browse · 50 MB max"}
        </span>
        <input
          type="file"
          aria-label="GTFS .zip archive"
          accept=".zip,application/zip"
          onChange={(e) => setFile(e.target.files?.[0] ?? null)}
        />
      </label>
      <div className="fieldPair">
        <label>
          City or agency name
          <input name="name" placeholder="Optional" maxLength={80} />
        </label>
        <label>
          Service date (optional)
          <input type="date" name="date" />
        </label>
      </div>
      <p className="finePrint">
        Use a public, scheduled feed from your agency or the{" "}
        <a
          href="https://mobilitydatabase.org/"
          target="_blank"
          rel="noreferrer"
        >
          Mobility Database
        </a>
        . Leave the date blank to choose an active day automatically. Imported
        feeds are shared with everyone on this server until removed or
        restarted.
      </p>
    </div>
  );
}

/** Original vector skyline, composed in layers to keep the header crisp at any width. */
export function Skyline() {
  return (
    <svg
      className="sky"
      viewBox="0 0 900 300"
      aria-hidden="true"
      preserveAspectRatio="xMaxYMax meet"
    >
      <defs>
        <linearGradient id="sun" x2="0" y2="1">
          <stop stopColor="#ffb628" />
          <stop offset="1" stopColor="#ff7342" />
        </linearGradient>
        <pattern
          id="lights"
          width="8"
          height="10"
          patternUnits="userSpaceOnUse"
        >
          <rect width="3" height="5" fill="#fff4ca" opacity=".6" />
        </pattern>
        <pattern id="ties" width="80" height="64" patternUnits="userSpaceOnUse">
          <path d="M0 0L80 64M80 0 0 64" stroke="#1c3246" strokeWidth="5" />
        </pattern>
        <g id="windows">
          <rect
            width="27"
            height="17"
            y="9"
            rx="3"
            fill="var(--window,#263e52)"
          />
          <path d="M4 24l10-14h8L12 24" fill="var(--glint,#527084)" />
          <path d="M15 9v17" stroke="#163347" strokeWidth="2" />
        </g>
        <g id="door">
          <rect
            width="19"
            height="37"
            y="6"
            rx="2"
            fill="#a5b4b6"
            stroke="#4f6774"
          />
          <path d="M9.5 6v37" stroke="#4f6774" />
          <rect x="2" y="10" width="6" height="14" rx="1" fill="#21394e" />
          <rect x="11" y="10" width="6" height="14" rx="1" fill="#21394e" />
        </g>
        <g id="car">
          <rect x="3" y="-4" width="190" height="46" rx="10" fill="#637e89" />
          <rect x="16" y="-7" width="46" height="6" rx="2" fill="#708992" />
          <rect x="123" y="-7" width="51" height="6" rx="2" fill="#708992" />
          <rect
            width="196"
            height="44"
            rx="5"
            fill="#fff5d9"
            stroke="#263e52"
            strokeWidth="1.5"
          />
          <path d="M0 28h196v14H0z" fill="#c8d1ca" />
          <path d="M0 28h196v6H0z" fill="#ef602e" />
          <path d="M0 38h196M0 5h196" stroke="#7e9399" strokeWidth="1.2" />
          {[8, 66, 124, 166].map((x) => (
            <use key={x} href="#door" x={x} />
          ))}
          {[33, 91, 135].map((x) => (
            <use key={x} href="#windows" x={x} />
          ))}
          <rect x="5" y="44" width="186" height="5" fill="#1a3248" />
          {[16, 42, 146, 173].map((x) => (
            <circle key={x} cx={x} cy="48" r="6" fill="#1a3248" />
          ))}
        </g>
        <g id="tower">
          <path d="M0 0h36v178H0z" fill="currentColor" />
          <path d="M3 5h30v160H3z" fill="url(#lights)" />
          <path d="M26 0h10v178H26z" fill="#24374c" opacity=".24" />
        </g>
        <g id="cloud" fill="#fffaf0">
          <path d="M0 0q2-9 19-8c3-19 31-25 44-5q24-5 29 13z" />
          <rect x="-18" width="130" height="3" rx="2" />
        </g>
      </defs>
      <g className="nightSky">
        {Array.from({ length: 52 }, (_, i) => (
          <circle
            key={i}
            cx={110 + ((i * 173) % 780)}
            cy={19 + ((i * i * 19 + i * 37) % 137)}
            r={i % 7 === 0 ? 1.65 : 0.85}
            fill="#d1e7ff"
            opacity={0.38 + (i % 5) * 0.13}
          />
        ))}
        <circle cx="496" cy="116" r="72" fill="#aecbff" opacity=".065" />
        <circle cx="496" cy="116" r="56" fill="#aecbff" opacity=".12" />
        <circle cx="496" cy="116" r="44" fill="#ffefd1" />
        <path d="M470 88a40 40 0 0 0 45 63 44 44 0 0 1-45-63" fill="#e4d5ba" />
      </g>
      <g className="daySky">
        <circle cx="516" cy="159" r="113" fill="#ffc053" opacity=".17" />
        <circle cx="516" cy="159" r="91" fill="url(#sun)" />
        <g opacity=".96">
          <use href="#cloud" transform="translate(222 118) scale(.86)" />
          <use href="#cloud" transform="translate(394 139) scale(.76)" />
          <use href="#cloud" transform="translate(682 89) scale(.73)" />
          <use href="#cloud" transform="translate(825 118) scale(.59)" />
        </g>
        <g fill="none" stroke="#394860" strokeLinecap="round" strokeWidth="2">
          <path d="M368 90q7 0 9 6 3-6 10-6M393 75q6 0 8 5 3-5 8-5M334 108q4 0 7 4 1-4 6-4" />
        </g>
      </g>
      {Array.from({ length: 35 }, (_, i) => {
        const y = 221 - ((i * 31) % 53) - Math.min(i * 2, 45);
        return (
          <rect
            key={i}
            x={84 + i * 24}
            y={y}
            width={27 + (i % 4)}
            height="163"
            fill={i % 2 ? "var(--far-a,#e5b38c)" : "var(--far-b,#edc39b)"}
          />
        );
      })}
      <g color="var(--tower-a,#aaafb0)">
        {[153, 211, 269, 332, 418, 486, 542, 575, 663, 707, 766, 824, 863].map(
          (x, i) => (
            <use
              href="#tower"
              key={x}
              x={x}
              y={
                [
                  190, 173, 185, 162, 159, 165, 138, 120, 143, 133, 148, 136,
                  163,
                ][i]
              }
            />
          ),
        )}
      </g>
      <g transform="translate(608 30)">
        <path d="M34 0v43M33 30h2v23" stroke="#46627a" strokeWidth="2" />
        <path
          d="M26 62V44h5V32h6v12h5v18h6v17h7v20h8v113H5V99h7V79h7V62z"
          fill="#536f82"
        />
        <path d="M26 62V44h5V32h3v180H7V99h7V79h7V62z" fill="#8199a2" />
        <path
          d="M23 71h20v140H23zM9 103h11v90H9zm38 0h11v90H47z"
          fill="url(#lights)"
        />
        <path
          d="M27 54v138m7-141v140m7-124v120"
          stroke="#e8d5ae"
          strokeWidth="1.5"
        />
      </g>
      <path d="M752 202V119h7l10-37 11 37h8v83z" fill="#718895" />
      <path d="M769 69v133" stroke="#587187" strokeWidth="2" />
      <g color="var(--tower-b,#647f90)">
        {[317, 371, 455, 520, 553, 690, 734, 791, 875].map((x, i) => (
          <use
            key={x}
            href="#tower"
            x={x}
            y={[183, 177, 195, 185, 167, 153, 182, 136, 113][i]}
          />
        ))}
      </g>
      <g color="var(--tower-c,#405d73)">
        {[400, 490, 586, 651, 772, 855].map((x, i) => (
          <use
            key={x}
            href="#tower"
            x={x}
            y={[212, 181, 199, 168, 171, 164][i]}
          />
        ))}
      </g>
      <g fill="#364e5d">
        <path d="M471 179v-31q14-9 28 0v31l-14 6z" />
        <path d="M467 148l18-10 18 10z" />
        <path d="M474 179l-3 18m24-18 3 18" stroke="#354e61" strokeWidth="4" />
      </g>
      <g transform="translate(0 40) rotate(-2 630 150)">
        <path d="M225 197H920V207H225z" fill="#283d52" />
        <path d="M244 208H920V275H244z" fill="url(#ties)" />
        <path d="M253 212H925" stroke="#73909b" strokeWidth="3" />
        {[370, 570, 770].map((x) => (
          <path key={x} d={`M${x} 206h64l-20 22v61h-24v-61z`} fill="#243d54" />
        ))}
        <g transform="translate(360 144)">
          <use href="#car" x="402" />
          <use href="#car" x="203" />
          <use href="#car" x="4" />
          <path
            d="M-9-1H25Q35 0 37 9V44l-52-1 1-26Q-14 3-9-1z"
            fill="#213649"
            stroke="#112a40"
            strokeWidth="2"
          />
          <path d="M-7 5h32q5 0 6 6v12h-42V12z" fill="#486477" />
          <path d="M-8 21L5 6h9L1 21M18 22L29 9v7l-5 6" fill="#88aaba" />
          <path d="M-15 27h52v7h-52" fill="#fc6b31" />
          <circle cx="-7" cy="36" r="3.4" fill="#fff1ac" />
          <circle cx="29" cy="36" r="3.4" fill="#fff1ac" />
          <rect x="-12" y="43" width="47" height="6" rx="2" fill="#1b3044" />
          <circle cx="11" cy="11" r="6" fill="#fb6934" />
          <text
            x="11"
            y="14"
            textAnchor="middle"
            fill="white"
            fontWeight="800"
            fontSize="8"
          >
            5
          </text>
        </g>
      </g>
      <g fill="#334f60">
        {[318, 346, 815, 841, 880, 902].map((x, i) => (
          <circle
            key={x}
            cx={x}
            cy={256 - ((i * 9) % 22)}
            r={20 + (i % 3) * 4}
          />
        ))}
      </g>
    </svg>
  );
}

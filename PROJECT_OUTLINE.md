# Quorum — High-Density Optical Data Encoding (Experimental Rethink)

> **Experimental Philosophy:** This document is a living research & engineering blueprint, not a frozen specification. We are explicitly exploring first-principles alternatives to traditional QR codes and earlier spatial-carrier prototypes. Every physical-layer assumption (grid geometry, color space, anchors, basis-correlation coding, FEC) is treated as a testable hypothesis — we are free to pivot decisively whenever simulation or real-world optical tests reveal a better path.

---

## 1. Goals & Constraints

- **Pixel-First Density (Ignore Aesthetics):** Optimize strictly for maximum reliable bits per usable pixel/dot. No visual stealth or decorative texture constraints.
- **Megapixel Capacity Target:** Explore pushing single-code (or burst-captured) megapixel-class images to **> 50 KB of net payload** (compressed + error-corrected) in balance with real-world reliability.
- **Target Media:**
  - **Primary target:** **Printed media** (color inkjet/laser on paper, photographed by a smartphone camera under imperfect lighting, shadows, curl, and glare).
  - **Primary testbed:** **Monitor-to-camera** (fast iteration on LCD/OLED displays before and alongside physical print runs).
- **Multi-Frame Capture:** Leverage multi-photo bursts / video streams — automatically picking the sharpest frame, aligning and averaging continuous signal measurements across frames, and/or combining clean tiles from multiple angles to defeat localized glare.
- **Universal Media & Metadata Container:** Carry arbitrary rich payloads — text, HTML documents, small compressed images (WebP/AVIF), short audio clips (Opus), or raw binary — described by standardized, self-describing metadata.

---

## 2. Why Start Over (Baseband vs. Spatial Carriers)

Earlier spatial sine-wave carrier designs spend 75%+ of spatial resolution forming carrier cycles (`6–12 px/symbol`), sacrifice contrast to carrier/reference splitting, and suffer severe moiré against monitor RGB subpixels and printer halftones.

Switching to a **direct baseband color-symbol grid** combined with **flexible aspect ratios** and **continuous-signal decoding** unlocks an order-of-magnitude jump in density:

| Code Geometry | Grid Density | 3 bits/cell (8 colors) | 4 bits/cell (16 colors) | 5 bits/cell (32 colors) |
|---|---|---:|---:|---:|
| **1 MP Square** (`1024×1024`, `3×3` px/cell) | `341×341` (~116k cells) | ~28 KB | ~38 KB | ~47 KB |
| **1 MP Hex** (`1024×1024`, same spacing) | ~134k cells (+15.5%) | ~33 KB | ~44 KB | **~54 KB** |
| **4:3 Print/Screen on 12 MP Cam** (`6×6` cam px/cell) | `600×450` (~270k cells) | **~66 KB** | **~88 KB** | ~110 KB |
| **4:3 Hex on 12 MP Cam** (same spacing) | ~312k cells (+15.5%) | **~76 KB** | **~101 KB** | ~127 KB |

*(Estimates assume ~65% net efficiency after pilots, anchors, framing, and error correction; internal payload compression further multiplies effective capacity 3×–5× for text/HTML.)*

### Key Structural Win: Non-Square Aspect Ratios
Smartphone camera sensors are **4:3** (`4000×3000`), monitors are **16:9 / 16:10**, and paper sheets are **~1:1.3–1:1.4**. Forcing a 1:1 square like QR wastes **25% of the camera sensor**. Quorum natively supports arbitrary rectangular (and non-box hexagonal) footprints matched to the capture sensor and medium.

---

## 3. Clean Separation of Layers (Built for Fast Pivoting)

To let us radically change the physical signal encoding without rewriting the app or media handling, the system is split into four independent layers:

```text
[ Media + Metadata ]  -->  Layer 1: Quorum Container Format (QCF)
                                      |
                           Layer 2: Signal Coding & Error Resilience
                                    (Basis Correlation / Lattice / Soft-FEC)
                                      |
                           Layer 3: Physical Grid, Color & Anchors
                                    (Hex/Square, Complex Chroma/3D Gamut, Micro-Anchors)
                                      |
                           Layer 4: Capture & Optical Front-End
                                    (Multi-Frame Burst, Alignment, Calibration, Deconvolution)
```

---

## 4. Layer 1 — Standardized Media Container (QCF)

Independent of how symbols are drawn, every payload is wrapped in a compact binary envelope:

- **Fixed Preamble:** Magic bytes, format version, flags (compression codec: `None` / `Deflate` / `Zstd`; optional encryption/signature flag), total payload byte length.
- **Metadata Block (Compact TLV / CBOR):**
  - `mime_type`: Compact 1-byte enum for common types (`text/plain`, `text/markdown`, `text/html`, `image/webp`, `image/avif`, `audio/opus`, `application/octet-stream`) with arbitrary MIME string fallback.
  - `filename`, `title`, `created_at` (all optional, omitted if unused).
  - Optional `multi_part` fields (`transfer_id`, `part_index`, `total_parts`) for spanning multiple codes when a file exceeds single-code capacity.
- **Payload + Integrity:** Compressed content bytes + strong integrity digest (`CRC32` / `SHA-256`) so the decoder guarantees bit-exact output or cleanly reports failure.

At **50 KB net**, QCF can carry ~150–250 KB of text/HTML, a `640×480` WebP/AVIF image, or ~25–35 seconds of Opus speech audio.

---

## 5. Open Research Tracks & Physical-Layer Hypotheses

Everything below is structured as competing hypotheses to test quantitatively in our optical simulator and on real prints/monitors.

### Track A — Grid Geometry & Background Separation
- **Hexagonal vs. Square Lattice:**
  - A hexagonal lattice packs **$2/\sqrt{3} \approx 15.5\%$ more cells** per unit area at the same minimum neighbor separation, and its 6 equidistant neighbors match circular optical lens blur (PSF) better than a square grid.
  - **Test question:** How much real-world gain does hex provide on **printed** codes (where printer DPI >> cell size, so hex rasterizes cleanly) vs. **monitors** (where small cells interact with square display pixels — potentially favoring a pixel-aligned staggered brick layout)?
- **Non-Box Footprints & Clean Quiet Zone:**
  - The code does not need to be a rigid square box (especially with a hexagonal boundary).
  - Instead, we require a clean, high-contrast **quiet margin** around the code — naturally **pure white** (paper background) or **pure black / solid neutral** — for a defined distance so the detector immediately segments the foreground cluster from clutter without giant outer frames.

### Track B — Compact Anchors & Non-Rigid Mesh Registration
- **Why not QR finders?** QR finder boxes (`7×7` + separators × 3 corners) waste huge spatial area and still fail to track radial lens distortion or paper curl on dense grids.
- **Minimal Micro-Anchor Mesh:**
  - Place tiny, mathematically sharp **micro-anchors** (high autocorrelation peak, compact footprint — e.g., 1–4 cells or compact chromatic crosses) sparsely across the interior and perimeter (e.g., every `16–24` cells, **~1.5–3% total overhead**).
  - Each micro-anchor simultaneously provides:
    1. **Sub-pixel local `(x, y)` coordinates** → fits a smooth non-rigid mesh that tracks lens distortion, perspective, and **curved/creased paper**.
    2. **Local optical calibration** → measures local lighting, additive glare offset, color matrix drift, and local blur kernel (PSF) right where the data lives.
  - **Test question:** What is the smallest anchor footprint that reliably locks across a `300×300`+ grid under print halftone noise, blur, and tilt?

### Track C — Color Space, Complex Phasors & Print Gamut (CMYK ∩ sRGB)
- **Zero-Sum Complex Chromatic Phasors:**
  In linear light, projecting $(R, G, B)$ onto the 3-point DFT bin $k=1$ yields a single complex number per cell:
  $$z = R + G e^{i 2\pi/3} + B e^{i 4\pi/3} = \left(R - \frac{G + B}{2}\right) + i\frac{\sqrt{3}}{2}(G - B)$$
  - Under linear multiplicative lighting $\alpha$ and **additive neutral glare** $\beta$, $(R', G', B') = \alpha(R, G, B) + \beta(1, 1, 1)$ transforms to $z' = \alpha z$ — **additive white glare cancels identically**, and exposure/shadows leave phase $\arg(z)$ untouched.
  - Normalized complex correlation $\langle Z, P \rangle / (\|Z\|\|P\|)$ is automatically invariant to both scale and uniform hue rotation — making it an ideal tool for **blind anchor detection, pilot lock, and basis-correlation coding** before full color calibration.
  - *(Note: complex color-phasor correlation handles color-space rotation/scale; spatial 2D image rotation/scale is handled by the anchor geometry.)*
- **Pure Chroma (2D) vs. Full Printable 3D Color Space:**
  - Pure chroma sacrifices the luminance axis (~1 bit/cell less) in exchange for maximum lighting/glare immunity.
  - Adding local-relative luminance (calibrated by nearby micro-anchors) recovers that third dimension (+33% density).
  - **Print-First Gamut Design:** Because CMYK inks absorb light subtractively and cannot reproduce saturated sRGB pure blue/green, constellations must be sphere-packed inside the **CMYK ∩ sRGB intersection** (e.g., measured empirically from real inkjet/laser printouts photographed under multiple light sources), rather than theoretical sRGB cube corners alone.
- **Balanced Scrambling (Whitening):**
  - Pseudo-random whitening ensures every local neighborhood has uniform mean color/luminance, stabilizing camera auto-exposure/AWB and preventing systematic color bias.

### Track D — Signal-Domain Coding: Basis Correlation vs. Classical FEC
Reed–Solomon is optimal for hard-decision burst errors in clean digital bytes, but throwing away continuous analog cell measurements before decoding discards valuable SNR in noisy optical channels. We will directly explore and benchmark continuous-signal approaches:

1. **Basis-Component Correlation & Coded Modulation:**
   - Group $K$ cells into a complex vector $\mathbf{z} \in \mathbb{C}^K$ (or 3D color vector $\mathbb{R}^{3K}$) and project onto orthogonal / bi-orthogonal / maximally separated basis functions (e.g., **Complex Walsh–Hadamard**, **Zadoff–Chu / CAZAC**, **2D DCT/DFT superposed bases**, or multi-dimensional **Lattice Codes** such as $D_4$ / $E_8$).
   - **Key advantages to test:**
     - Correlating directly against continuous basis waveforms captures coherent processing gain across cells without premature hard slicing.
     - Complex-vector basis correlation inherits automatic local scale and phase-rotation resilience.
     - Natural synergy with **2D optical deconvolution (MMSE equalization)** to cancel neighbor-to-neighbor blur.
   - **Key trade-off to measure:** Pure 1-of-$M$ orthogonal basis signaling gives huge SNR margin but drops bits/cell as block size grows; **superposed multi-basis** and **lattice coded modulation** preserve high bits/cell while staying in the continuous signal domain.
2. **Soft-Decision Modern Codes (LDPC / Polar / Fountain):**
   - Feed continuous matched-filter / basis-correlation soft log-likelihood ratios (LLRs) — weighted by per-tile local SNR so glare-clipped regions become **erasures** rather than random bit flips — into a spatially interleaved soft decoder.
3. **Head-to-Head Benchmark:** Compare pure basis-correlation schemes, hybrid (inner basis/lattice + outer soft-LDPC or fountain code), and erasure-aware Reed–Solomon on the exact same degraded optical images to pick the highest **net reliable bits per pixel**.

### Track E — Multi-Photo Capture & Fusion
Instead of betting everything on one handheld snapshot:
- **Sharpness Gating:** Capture a rapid burst (e.g., 3–8 frames), score per-frame / per-tile high-frequency sharpness, and discard motion-blurred frames.
- **Continuous-Signal Frame Averaging:** Align frames onto the canonical grid via the micro-anchor mesh and average continuous analog cell vectors (or accumulate soft LLRs) before decoding — directly boosting SNR and suppressing sensor noise + print halftone grain.
- **Tile-Level Glare Fusion:** If Frame 1 has glossy reflection on the left and Frame 2 (slightly tilted) has reflection on the right, merge the highest-SNR tile estimates across frames so the combined decode succeeds effortlessly.

---

## 6. Experimental Roadmap

### Phase 1 — Modular Optical Simulator & Benchmark Harness (Kotlin/JVM)
Build a fast, headless testbed before committing to any final format or UI:
- **Realistic Channel Model:**
  - *Print degradation:* CMYK gamut compression + ink dot gain / crosstalk + halftone grain + paper curl/warp + uneven ambient lighting + glossy specular glare.
  - *Monitor degradation:* RGB subpixel grid + gamma + moiré + perspective tilt.
  - *Camera degradation:* Radial lens distortion + defocus/MTF blur + Bayer RGGB demosaicing + shot/read noise + white-balance shift + multi-frame slight jitter.
- **Pluggable Experiments:** Clean interfaces so we can swap and benchmark:
  - Square vs. Hex vs. Staggered-Brick grids,
  - Pure complex chroma vs. 3D printable color constellations (8 / 16 / 32 states),
  - Compact micro-anchor designs,
  - Basis-correlation / lattice modulation vs. soft-LDPC vs. erasure-RS,
  - Single-frame vs. multi-frame burst fusion.
- **Success Metric:** Measured **net recovered KB per megapixel** at ≥ 99% decode success across stress profiles (clean monitor, harsh glare monitor, standard office color print, creased/shadowed print).

### Phase 2 — Real-World Print & Monitor Validation
- Print physical test sheets (color laser + inkjet, multiple DPIs and physical sizes) and photograph them with real phone cameras under varied lighting (daylight, warm indoor LED, angled glare).
- Measure real empirical color confusion matrices, PSF blur kernels, and anchor lock rates — feed those real measurements back to refine the simulator and constellation.

### Phase 3 — Container, Multi-Frame Decoder & Android App
- Implement QCF container (compression + standardized metadata + rich viewers for text, HTML, images, audio, and binary export).
- Build the CameraX multi-frame burst capture + live tile-fusion progress UI (showing which tiles are locked vs. still obscured by glare).
- Generator/exporter targeting both print-ready high-DPI output (PDF/PNG with clean quiet zone) and monitor display.

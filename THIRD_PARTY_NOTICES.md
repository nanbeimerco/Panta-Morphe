# Third-Party Notices

Panta-Morphe is a Morphe patch source for Google Keyboard (Gboard) that combines
PixelBoard patches with the Mozkey Japanese IME engine and Zenz neural conversion
support. **No Google/Gboard APK binaries or proprietary assets are distributed in
this repository.**

## Components & Licenses

### 1. PixelBoard (Base Morphe Patch Framework & Gboard Patches)
- **Author**: Akshay Kadam (`@Akshayykadam`), based on upstream Gboard patches by Jason Wu (`@jasonwu1994`)
- **Repository**: https://github.com/Akshayykadam/PixelBoard
- **License**: GNU General Public License v3.0 (`LICENSE`)

### 2. Mozkey / Mozc (Japanese Input Method Engine & Dictionary)
- **Project**: Mozkey (derived from Google Mozc)
- **License**: BSD 3-Clause License (and associated open-source dictionary notices in Mozc: IPAdic / NAIST-jdic / Okinawa / Unicode CLDR / etc.)
- `mozc.data` and `libmozkey.so` are built from Mozkey open-source sources.

### 3. Zenz Neural Conversion Runtime & Model
- **Inference Engine**: `llama.cpp` — MIT License (https://github.com/ggml-org/llama.cpp)
- **Model**: `zenz-v3.2-small-Q5_K_M.gguf` (by Keita Miwa / `Miwa-Keita/zenz-v3.2-small-gguf`) — Apache License 2.0

### 4. Lucide Icons
- **Project**: Lucide (https://lucide.dev)
- **License**: ISC License

### 5. Morphe Patcher Toolchain
- **Project**: Morphe (`app.morphe.patches`)
- **License**: GNU General Public License v3.0

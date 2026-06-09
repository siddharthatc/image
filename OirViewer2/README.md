# OIR Viewer v2

A Java/Swing desktop viewer for **Olympus OIR (Olympus Image Format Raw)** microscopy files.
The file parser is a faithful Java port of **OME Bio-Formats `OIRReader.java`** — the same engine
used by ImageJ/Fiji and every major bioimaging platform to open OIR files.

---

## Key difference from v1

| | v1 (broken) | v2 (this) |
|---|---|---|
| Parse strategy | Block-index at end of file (oirfile.py approach) | **Sequential scan from offset 16** (bio-formats approach) |
| Pixel block detection | Type-field based block index | `check == 3` heuristic + UID validation |
| XML discovery | Tag-matched from block index | `findNextXML` forward scan |
| Known to work | ❌ No sample files confirmed | ✅ Same logic as Bio-Formats / ImageJ |

---

## Build & Run

### Requirements
- Java **17+** JDK  
- Maven **3.6+**

### Maven
```bash
mvn package
java -jar dist/OirViewer.jar
```

### Manual (no Maven)
```bash
mkdir -p out
find src -name "*.java" > sources.txt
javac -d out @sources.txt
jar cfe OirViewer.jar com.oirviewer.ui.OirViewerApp -C out .
java -jar OirViewer.jar
```

---

## Features

| Feature | |
|---|---|
| Raw 16-bit pixel display | Decodes uint16 little-endian planes directly |
| Z-stack navigation | Slider scrubs all depth slices |
| Time-lapse navigation | Slider steps through time points |
| Multi-channel | Individual buttons with false-colour LUTs |
| Composite | Additive RGB merge of all channels (⊕ All) |
| Auto-contrast | Histogram percentile clip |
| Min/Max sliders | Manual window/level control |
| Zoom & Pan | Mouse-wheel zoom centred on cursor; drag to pan |
| Pixel readout | Hover → X Y raw-value in status bar |
| Thumbnail window | Reads embedded BMP from file (separate window) |
| Metadata panel | Dimensions, channels, wavelengths, physical size |
| Drag & Drop | Drop `.oir` file onto window to open |

---

## Project layout

```
src/
  com/oirviewer/
    core/
      LittleEndianStream.java   ← low-level file I/O (mirrors bio-formats RandomAccessInputStream)
      OirParser.java            ← OIR sequential parser (port of OIRReader.java)
      OirException.java
      ImageRenderer.java        ← 16-bit→ARGB, LUTs, compositing
    ui/
      OirViewerApp.java         ← main window
      ImageCanvas.java          ← zoom/pan display
      InfoPanel.java            ← metadata sidebar
      ThumbnailWindow.java      ← floating BMP preview
```

---

## Parser notes (OirParser.java)

The OIR format is documented only via reverse-engineering.
The bio-formats OIRReader is the most tested open implementation (supports files from FV3000, FV1000, VS200, etc.).

**Sequential scan approach:**

1. Validate `OLYMPUSRAWFORMAT` magic (16 bytes)  
2. Seek to `0xFFFFFFFF` marker at offset 16  
3. Skip reference pixel blocks (type 2)  
4. Read first XML block (image dimensions, channels, axes)  
5. Read main pixel blocks (type 3) — each preceded by a UID string  
6. Read second XML block  
7. Scan forward for `<?xml` markers interleaved with more pixel blocks  

**UID format:** `z001t001_0_1_<channel-guid>_<block-index>`  
→ encodes Z slice, T timepoint, channel GUID, and which sub-block within the plane.

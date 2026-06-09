package com.oirviewer.core;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;
import java.util.regex.*;
import javax.xml.parsers.*;
import org.w3c.dom.*;
import org.xml.sax.SAXException;

/**
 * OIR file parser, ported faithfully from bio-formats OIRReader.java.
 *
 * Key insight: OIR files are parsed SEQUENTIALLY from offset 16.
 * Pixel blocks (type=3) and XML blocks are interleaved.
 * Each pixel block has a UID like "z001t001_0_1_<guid>_0" that encodes Z, T, channel, block-within-plane.
 *
 * The block-index at the end of file (from oirfile.py) is a different (newer?) format variant.
 * This parser uses the bio-formats sequential approach which is known to work.
 */
public class OirParser implements AutoCloseable {

    // ── Raw pixel block: file + byte offset + byte length ────────
    public static class PixelBlock {
        public final String file;
        public final long   offset;   // offset to start of the UID block header
        public final int    length;   // pixel data byte count
        public int yStart = 0;        // set after all blocks are parsed
        public int yEnd   = 0;

        PixelBlock(String file, long offset, int length) {
            this.file = file; this.offset = offset; this.length = length;
        }
    }

    // ── CZT key for the plane map ────────────────────────────────
    public static class CZTKey {
        public final int c, z, t;
        CZTKey(int c, int z, int t) { this.c = c; this.z = z; this.t = t; }

        @Override public boolean equals(Object o) {
            if (!(o instanceof CZTKey)) return false;
            CZTKey k = (CZTKey) o;
            return c == k.c && z == k.z && t == k.t;
        }
        @Override public int hashCode() { return Objects.hash(c, z, t); }
        @Override public String toString() { return "C=" + c + " Z=" + z + " T=" + t; }
    }

    // ── Channel ──────────────────────────────────────────────────
    public static class Channel {
        public String  id   = "";
        public String  name = "";
        public int     laserIndex  = -1;
        public Double  excitationWavelength = null;
        public Double  emissionWavelength   = null;
        public int[]   color = null;   // RGB, may be null

        Channel() {}
        Channel(Channel src) {
            this.id = src.id; this.name = src.name; this.laserIndex = src.laserIndex;
            this.excitationWavelength = src.excitationWavelength;
            this.emissionWavelength   = src.emissionWavelength;
            this.color = src.color;
        }
    }

    // ── Parsed image properties ──────────────────────────────────
    private int sizeX, sizeY, sizeZ = 1, sizeC = 1, sizeT = 1;
    private int pixelDepth = 2;   // bytes per sample
    private int bitsPerPixel = 16;
    private boolean littleEndian = true;
    private String baseName = "";
    private String acquisitionDate = "";

    private double physicalSizeX = 0, physicalSizeY = 0, physicalSizeZ = 0;

    private final List<Channel>   channels    = new ArrayList<>();
    private final Map<String, PixelBlock> pixelBlocks  = new LinkedHashMap<>();
    private int    blocksPerPlane = 0;

    // Final plane map: CZT → ordered array of PixelBlocks
    private final Map<CZTKey, PixelBlock[]> planeMap = new LinkedHashMap<>();

    private int minZ = Integer.MAX_VALUE, minT = Integer.MAX_VALUE;

    private int optimalTileHeight = 32;

    // For reading pixel data
    private final Map<String, RandomAccessFile> openFiles = new HashMap<>();

    // ─────────────────────────────────────────────────────────────
    //  Constructor / entry point
    // ─────────────────────────────────────────────────────────────

    public OirParser(String path) throws IOException, OirException {
        readPixelsFile(path);
        buildPlaneMap();
        computeYCoords();
    }

    // ─────────────────────────────────────────────────────────────
    //  Step 1: sequential file scan (bio-formats readPixelsFile logic)
    // ─────────────────────────────────────────────────────────────

    private void readPixelsFile(String file) throws IOException, OirException {
        try (LittleEndianStream s = new LittleEndianStream(file)) {

            // Validate magic
            byte[] magic = new byte[16];
            s.readFully(magic);
            if (!"OLYMPUSRAWFORMAT".equals(new String(magic, "ASCII")))
                throw new OirException("Not an OIR file");

            // Seek to first block area: skip to first 0xFFFFFFFF marker
            s.seek(16);
            if (!seekToMarker(s)) return;
            s.skipBytes(4); // skip 4 bytes after marker

            // Skip any leading reference pixel blocks (store=false)
            long pixelStart = s.pos();
            while (skipPixelBlock(file, s, false));

            // If nothing was skipped and this is the main file, try again after another marker
            if (s.pos() == pixelStart) {
                if (!seekToMarker(s)) return;
                s.skipBytes(4);
            }

            // First XML block
            readXMLBlock(s);

            // Main pixel blocks (store=true)
            while (skipPixelBlock(file, s, true));

            // Second XML block
            readXMLBlock(s);

            // Remaining XML + pixel interleaved
            while (s.pos() < s.length() - 16) {
                if (!findNextXML(s)) break;

                // We found "<?xml" — back up to read the length prefix
                // bio-formats: s.seek(fp - 9); int length = s.readInt();
                long xmlStart = s.pos(); // currently pointing to '<?xml'
                s.seek(xmlStart - 9);
                int length = s.readInt();
                if (length <= 0 || s.pos() + length > s.length()) break;

                long fp = s.pos();
                if (fp + length > s.length()) break;
                String xml = s.readString(length);
                if (!xml.startsWith("<?xml")) {
                    s.seek(fp - 2);
                    continue;
                }
                xml = xml.trim();
                parseXML(xml);

                boolean expectPixel = xml.endsWith(":frameProperties>");
                if (expectPixel) {
                    while (skipPixelBlock(file, s, true));
                }
            }
        }
    }

    // ─────────────────────────────────────────────────────────────
    //  Sequential helpers
    // ─────────────────────────────────────────────────────────────

    /** Seek forward until 0xFFFFFFFF int is found. Returns false if EOF. */
    private boolean seekToMarker(LittleEndianStream s) throws IOException {
        while (s.pos() + 4 <= s.length()) {
            int v = s.readInt();
            if (v == 0xFFFFFFFF) return true;
        }
        return false;
    }

    /**
     * Bio-formats skipPixelBlock logic:
     *   read checkLength (int), check (int)
     *   if check != 3 → not a pixel block → seek back, return false
     *   skip 8, read uidLength (int), check checkLength == uidLength+12
     *   read uid string, read pixelBytes (int), skip 4
     *   if store → record PixelBlock
     *   skip pixelBytes
     */
    private boolean skipPixelBlock(String file, LittleEndianStream s, boolean store) throws IOException {
        long offset = s.pos();
        if (offset + 8 >= s.length()) return false;

        int checkLength = s.readInt();
        int check       = s.readInt();

        if (check != 3) {
            s.seek(offset);
            if (check == 2) {
                // skip BMP-like block
                s.seek(offset + checkLength + 8);
                return true;
            }
            return false;
        }

        s.skipBytes(8); // unknown fields
        int uidLength = s.readInt();
        if (checkLength != uidLength + 12) {
            s.seek(offset);
            return false;
        }
        String uid = s.readString(uidLength);

        if (s.pos() + 4 >= s.length()) return false;

        int pixelBytes = s.readInt();
        s.skipBytes(4); // unknown

        if (store && pixelBytes > 0) {
            PixelBlock block = new PixelBlock(file, offset, pixelBytes);
            pixelBlocks.put(uid, block);
            int blockIdx = getBlockIndex(uid);
            if (blockIdx >= blocksPerPlane) blocksPerPlane = blockIdx + 1;
        } else if (pixelBytes <= 0) {
            return false;
        }

        s.skipBytes(pixelBytes);
        return true;
    }

    /** Bio-formats readXMLBlock: reads a multi-XML block starting at current pos */
    private void readXMLBlock(LittleEndianStream s) throws IOException {
        if (s.pos() + 8 >= s.length()) return;
        long blockStart = s.pos();
        int totalBlockLength = s.readInt();
        if (totalBlockLength <= 0) return;
        long end = s.pos() + totalBlockLength - 4;
        if (end > s.length()) end = s.length();
        s.skipBytes(4); // unknown

        int defaultSkip = 36;
        while (s.pos() < end) {
            long start = s.pos();
            s.skipBytes(defaultSkip);
            if (s.pos() + 4 > s.length()) break;
            int xmlLength = s.readInt();

            if (xmlLength <= 32) {
                // short uid header
                if (s.pos() + xmlLength > s.length()) break;
                s.readString(xmlLength); // uid
                if (s.pos() + 4 > s.length()) break;
                xmlLength = s.readInt();
            } else if (xmlLength < 0 || xmlLength >= s.length() - s.pos()) {
                // try alternative offsets
                s.seek(s.pos() - 40);
                if (s.pos() + 4 > s.length()) break;
                xmlLength = s.readInt();
                if (xmlLength <= 0 || xmlLength + s.pos() > s.length()) {
                    s.seek(start);
                    xmlLength = s.readInt();
                    if (xmlLength <= 0 || xmlLength + s.pos() > s.length()) return;
                }
                if (xmlLength > 1024) return;
                s.readString(xmlLength); // uid
                if (s.pos() + 4 > s.length()) break;
                xmlLength = s.readInt();
                if (xmlLength < 0 || xmlLength > totalBlockLength) {
                    // scan for correct length
                    s.seek(blockStart + 4);
                    int skipped = 0;
                    while (s.pos() + 4 < s.length()) {
                        int v = s.readInt();
                        if (v == totalBlockLength - skipped) {
                            xmlLength = totalBlockLength - skipped;
                            defaultSkip = skipped - 4;
                            break;
                        }
                        skipped += 4;
                        if (skipped > totalBlockLength) { s.seek(end); return; }
                    }
                }
            }

            if (xmlLength <= 32 || s.pos() + xmlLength > end + 8) break;

            long fp = s.pos();
            if (fp + xmlLength > s.length()) break;
            String xml = s.readString(xmlLength).trim();
            if (!xml.startsWith("<?xml")) break;
            parseXML(xml);
        }
    }

    /** Find "<?xml" string in stream, returns false at EOF */
    private boolean findNextXML(LittleEndianStream s) throws IOException {
        byte[] pattern = "<?xml".getBytes("ASCII");
        int matched = 0;
        while (s.pos() < s.length()) {
            int b = s.readByte() & 0xFF;
            if (b == pattern[matched]) {
                matched++;
                if (matched == pattern.length) return true;
            } else {
                matched = (b == pattern[0]) ? 1 : 0;
            }
        }
        return false;
    }

    // ─────────────────────────────────────────────────────────────
    //  Step 2: XML parsing
    // ─────────────────────────────────────────────────────────────

    private void parseXML(String xml) {
        try {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            dbf.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            dbf.setFeature("http://xml.org/sax/features/external-general-entities", false);
            dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            DocumentBuilder db = dbf.newDocumentBuilder();
            db.setErrorHandler(null);
            Document doc = db.parse(new java.io.ByteArrayInputStream(xml.getBytes("UTF-8")));
            Element root = doc.getDocumentElement();
            String tag = root.getTagName();
            if (tag.endsWith("imageProperties") || tag.endsWith("lsmimage:imageProperties")) {
                parseImageProperties(root);
            } else if (tag.endsWith("frameProperties")) {
                parseFrameProperties(root);
            }
        } catch (Exception e) {
            // skip malformed XML blocks silently
        }
    }

    private void parseFrameProperties(Element root) {
        // commonframe:imageDefinition
        Element imageDef = firstChild(root, "imageDefinition");
        if (imageDef != null) {
            String w = textOf(imageDef, "width");
            String h = textOf(imageDef, "height");
            String d = textOf(imageDef, "depth");
            String bc = textOf(imageDef, "bitCounts");
            String ct = textOf(imageDef, "colorType");

            if (w != null && !w.isEmpty()) sizeX = Integer.parseInt(w);
            if (h != null && !h.isEmpty()) sizeY = Integer.parseInt(h);
            if (d != null && !d.isEmpty()) {
                boolean rgb = "RGB".equalsIgnoreCase(ct);
                pixelDepth = Integer.parseInt(d);
                if (rgb) pixelDepth /= 3;
            }
            if (bc != null && !bc.isEmpty()) {
                boolean rgb = "RGB".equalsIgnoreCase(ct);
                bitsPerPixel = Integer.parseInt(bc);
                if (rgb) bitsPerPixel /= 3;
            }
        }
        // name for dimension ordering
        Element general = firstChild(root, "general");
        if (general != null) {
            String nm = textOf(general, "name");
            if (nm != null) baseName = nm;
        }
    }

    private void parseImageProperties(Element root) {
        // acquisition date
        Element general = firstChild(root, "general");
        if (general != null) {
            String dt = textOf(general, "creationDateTime");
            if (dt != null) acquisitionDate = dt;
        }

        // image dimensions
        Element imageInfo = firstChild(root, "imageInfo");
        if (imageInfo != null) {
            String w = textOf(imageInfo, "width");
            String h = textOf(imageInfo, "height");
            if (w != null && sizeX == 0) sizeX = Integer.parseInt(w);
            if (h != null && sizeY == 0) sizeY = Integer.parseInt(h);

            // axes: ZSTACK, TIMELAPSE, LAMBDA
            NodeList axes = imageInfo.getElementsByTagName("*");
            for (int i = 0; i < axes.getLength(); i++) {
                Element el = (Element) axes.item(i);
                if (localName(el).equals("axis") && el.hasAttribute("enable")) {
                    parseAxis(el);
                }
            }

            // channels
            NodeList chNodes = imageInfo.getElementsByTagName("*");
            for (int i = 0; i < chNodes.getLength(); i++) {
                Node n = chNodes.item(i);
                if (!(n instanceof Element)) continue;
                Element el = (Element) n;
                if (!localName(el).equals("channel")) continue;
                if (!el.hasAttribute("id")) continue;

                Channel c = new Channel();
                c.id = el.getAttribute("id");
                String orderStr = el.getAttribute("order");
                int index = orderStr.isEmpty() ? channels.size() : Integer.parseInt(orderStr) - 1;
                String nm = textOf(el, "name");
                if (nm != null) c.name = nm;

                String sw = textOf(el, "startWavelength");
                String ew = textOf(el, "endWavelength");
                if (sw != null) c.excitationWavelength = Double.parseDouble(sw);
                if (ew != null) c.emissionWavelength   = Double.parseDouble(ew);

                // pixel depth from channel if not set
                Element depth = firstChild(el, "depth");
                Element bcount = firstChild(el, "bitCounts");
                Element ct = firstChild(el, "colorType");
                if (depth != null) {
                    boolean rgb = ct != null && "RGB".equalsIgnoreCase(ct.getTextContent().trim());
                    int d = Integer.parseInt(depth.getTextContent().trim());
                    if (rgb) d /= 3;
                    if (pixelDepth == 2 || pixelDepth == 0) pixelDepth = d;
                }

                // physical size from channel length element
                Element length = firstChild(el, "length");
                if (length != null && physicalSizeX == 0) {
                    String xl = textOf(length, "x");
                    String yl = textOf(length, "y");
                    if (xl != null) physicalSizeX = Double.parseDouble(xl);
                    if (yl != null) physicalSizeY = Double.parseDouble(yl);
                }

                // RGB element channels
                NodeList elemChs = el.getElementsByTagName("*");
                boolean hasElementChannels = false;
                for (int ec = 0; ec < elemChs.getLength(); ec++) {
                    Element ecEl = (Element) elemChs.item(ec);
                    if (!localName(ecEl).equals("elementChannel")) continue;
                    hasElementChannels = true;
                    Channel comp = new Channel(c);
                    comp.id = ecEl.getAttribute("id");
                    String compOrder = ecEl.getAttribute("order");
                    int compIdx = compOrder.isEmpty() ? 0 : Integer.parseInt(compOrder) - 1;
                    String compName = textOf(ecEl, "name");
                    if (compName != null) comp.name += " - " + compName;
                    insertChannel(index * 3 + compIdx, comp);
                }
                if (!hasElementChannels) {
                    insertChannel(index, c);
                }
            }

            // pixel resolution
            Element res = firstChildDeep(imageInfo, "pixelResolution");
            if (res != null && physicalSizeX == 0) {
                String xl = textOf(res, "x");
                String yl = textOf(res, "y");
                String zl = textOf(res, "z");
                if (xl != null) physicalSizeX = Double.parseDouble(xl);
                if (yl != null) physicalSizeY = Double.parseDouble(yl);
                if (zl != null) physicalSizeZ = Double.parseDouble(zl);
            }
        }

        // acquisition → imagingParam → axes
        Element acq = firstChild(root, "acquisition");
        if (acq == null) acq = firstChildDeep(root, "acquisition");
        if (acq != null) {
            Element imagingParam = firstChildDeep(acq, "imagingParam");
            if (imagingParam != null) {
                NodeList axes = imagingParam.getElementsByTagName("*");
                for (int i = 0; i < axes.getLength(); i++) {
                    if (!(axes.item(i) instanceof Element)) continue;
                    Element el = (Element) axes.item(i);
                    if (localName(el).equals("axis")
                        && "true".equals(el.getAttribute("enable"))) {
                        parseAxis(el);
                    }
                }
                // physical resolution fallback
                if (physicalSizeX == 0) {
                    Element res = firstChildDeep(imagingParam, "pixelResolution");
                    if (res != null) {
                        String xl = textOf(res, "x");
                        String yl = textOf(res, "y");
                        String zl = textOf(res, "z");
                        if (xl != null) physicalSizeX = Double.parseDouble(xl);
                        if (yl != null) physicalSizeY = Double.parseDouble(yl);
                        if (zl != null) physicalSizeZ = Double.parseDouble(zl);
                    }
                }
            }
        }

        // clean up nulls
        channels.removeIf(Objects::isNull);
    }

    private void parseAxis(Element el) {
        String axisName = textOf(el, "axis");
        String maxSize  = textOf(el, "maxSize");
        String startPos = textOf(el, "startPosition");
        String step     = textOf(el, "step");
        if (axisName == null || maxSize == null) return;

        int sz = Integer.parseInt(maxSize);
        if ("ZSTACK".equals(axisName)   && sizeZ <= 1) sizeZ = sz;
        else if ("TIMELAPSE".equals(axisName) && sizeT <= 1) sizeT = sz;
        else if ("LAMBDA".equals(axisName))    sizeC = sz;
    }

    // ─────────────────────────────────────────────────────────────
    //  Step 3: build plane map from parsed pixel blocks
    // ─────────────────────────────────────────────────────────────

    private void buildPlaneMap() {
        if (pixelBlocks.isEmpty()) return;

        // Compute actual sizeZ / sizeT from UIDs if missing blocks
        int maxNumberOfBlocks = 0;
        for (String uid : pixelBlocks.keySet()) {
            int b = getBlockIndex(uid);
            if (b >= maxNumberOfBlocks) maxNumberOfBlocks = b + 1;
        }
        if (maxNumberOfBlocks == 0) maxNumberOfBlocks = 1;
        blocksPerPlane = Math.max(blocksPerPlane, maxNumberOfBlocks);

        // Check if blocks × planes == total
        int expectedTotal = blocksPerPlane * sizeZ * sizeT * Math.max(1, channels.size());
        if (expectedTotal != pixelBlocks.size()) {
            // Recompute Z/T range from UIDs
            int maxZ = 0, maxT = 0;
            minZ = Integer.MAX_VALUE; minT = Integer.MAX_VALUE;
            for (Map.Entry<String, PixelBlock> e : pixelBlocks.entrySet()) {
                String uid = e.getKey();
                int b = getBlockIndex(uid);
                if (b == blocksPerPlane - 1) {
                    int z = getZ(uid); int t = getT(uid);
                    maxZ = Math.max(maxZ, z); maxT = Math.max(maxT, t);
                    minZ = Math.min(minZ, z); minT = Math.min(minT, t);
                }
            }
            if (minZ == Integer.MAX_VALUE) minZ = 0;
            if (minT == Integer.MAX_VALUE) minT = 0;
            sizeZ = (maxZ - minZ) + 1;
            sizeT = (maxT - minT) + 1;
        } else {
            minZ = 0; minT = 0;
        }

        // If channels list is still empty, synthesize from UIDs
        if (channels.isEmpty()) {
            Set<String> guids = new LinkedHashSet<>();
            for (String uid : pixelBlocks.keySet()) guids.add(extractGuid(uid));
            int idx = 0;
            for (String g : guids) {
                Channel c = new Channel();
                c.id = g;
                c.name = "CH" + (++idx);
                channels.add(c);
            }
        }
        if (channels.size() > 1) sizeC = 1; // C is already the channel count, not multiplied

        // Build CZT → PixelBlock[] map
        for (Map.Entry<String, PixelBlock> e : pixelBlocks.entrySet()) {
            String uid = e.getKey();
            int z = getZ(uid) - minZ;
            int t = getT(uid) - minT;
            int c = getChannelIndex(uid);
            int b = getBlockIndex(uid);
            if (c < 0) continue;

            CZTKey key = new CZTKey(c, z, t);
            if (!planeMap.containsKey(key)) planeMap.put(key, new PixelBlock[blocksPerPlane]);
            planeMap.get(key)[b] = e.getValue();
        }
    }

    /** Assign yStart/yEnd to every block so we can do partial-row reads */
    private void computeYCoords() {
        if (sizeX <= 0 || pixelDepth <= 0) return;
        int bytesPerLine = sizeX * pixelDepth;
        for (PixelBlock[] blocks : planeMap.values()) {
            int yStart = 0;
            for (PixelBlock b : blocks) {
                if (b == null) continue;
                b.yStart = yStart;
                int nLines = b.length / bytesPerLine;
                if (nLines > optimalTileHeight) optimalTileHeight = nLines;
                yStart += nLines;
                b.yEnd = yStart;
            }
            // fix sizeY from actual block data if metadata was wrong
            if (yStart > sizeY) sizeY = yStart;
        }
    }

    // ─────────────────────────────────────────────────────────────
    //  Public pixel-reading API
    // ─────────────────────────────────────────────────────────────

    /**
     * Read a full plane as raw bytes (little-endian, pixelDepth bytes per sample).
     * @param c channel index
     * @param z z-slice index
     * @param t time index
     */
    public byte[] readPlaneBytes(int c, int z, int t) throws IOException {
        PixelBlock[] blocks = planeMap.get(new CZTKey(c, z, t));
        if (blocks == null) return new byte[sizeX * sizeY * pixelDepth];

        byte[] buf = new byte[sizeX * sizeY * pixelDepth];
        for (PixelBlock block : blocks) {
            if (block == null) continue;
            int destOffset = block.yStart * sizeX * pixelDepth;
            int toCopy    = Math.min(block.length, buf.length - destOffset);
            if (toCopy <= 0) continue;

            RandomAccessFile raf = getFile(block.file);
            raf.seek(block.offset);

            // Re-parse block header to reach pixel data (same as bio-formats copyPixelBlock)
            int checkLength = readIntLE(raf);
            int check       = readIntLE(raf);
            if (check != 3) continue;
            raf.skipBytes(8);
            int uidLen = readIntLE(raf);
            raf.skipBytes(uidLen);
            int pixelBytes = readIntLE(raf);
            raf.skipBytes(4); // unknown

            raf.readFully(buf, destOffset, toCopy);
        }
        return buf;
    }

    /**
     * Convenience: decode raw bytes to short[] (uint16 or uint8 widened to short).
     */
    public short[] readPlaneSamples(int c, int z, int t) throws IOException {
        byte[] raw = readPlaneBytes(c, z, t);
        int n = sizeX * sizeY;
        short[] out = new short[n];
        if (pixelDepth == 1) {
            for (int i = 0; i < n && i < raw.length; i++) out[i] = (short)(raw[i] & 0xFF);
        } else {
            // little-endian uint16
            ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < n && bb.remaining() >= 2; i++) out[i] = bb.getShort();
        }
        return out;
    }

    // ─────────────────────────────────────────────────────────────
    //  UID helpers (bio-formats exact logic)
    // ─────────────────────────────────────────────────────────────

    /** z001t001_... → 0 (0-based) */
    private int getZ(String uid) {
        int i = uid.indexOf('z');
        if (i < 0) return 0;
        return Integer.parseInt(uid.substring(i+1, i+4)) - 1;
    }

    /** z001t001_... → 0 (0-based) */
    private int getT(String uid) {
        int i = uid.indexOf('t');
        if (i < 0) return 0;
        String sub = uid.substring(i+1);
        int end = sub.indexOf('_');
        if (end < 0) return 0;
        return Integer.parseInt(sub.substring(0, end)) - 1;
    }

    /** Last _N → block index */
    private int getBlockIndex(String uid) {
        int i = uid.lastIndexOf('_');
        if (i < 0) return 0;
        try { return Integer.parseInt(uid.substring(i+1)); } catch (NumberFormatException e) { return 0; }
    }

    /**
     * Match channel GUID from UID → channels list index.
     * UID format: (l/z/t prefix)_num_num_<guid>_blockIdx
     */
    private int getChannelIndex(String uid) {
        String guid = extractGuid(uid);
        for (int i = 0; i < channels.size(); i++) {
            if (channels.get(i).id.equals(guid)) return i;
        }
        // fallback: lambda prefix l001...
        if (uid.startsWith("l")) {
            try { return Integer.parseInt(uid.substring(1, 4)) - 1; } catch (Exception e) { /**/ }
        }
        return 0;
    }

    private String extractGuid(String uid) {
        // UID: prefix_A_B_<guid>_blockIdx
        // guid is everything before the last underscore, after the 3rd underscore (after prefix)
        // bio-formats: toParse = uid without last "_N", channelSignature = last segment of that
        String withoutBlock = uid.substring(0, uid.lastIndexOf('_'));
        return withoutBlock.substring(withoutBlock.lastIndexOf('_') + 1);
    }

    // ─────────────────────────────────────────────────────────────
    //  Getters
    // ─────────────────────────────────────────────────────────────

    public int getSizeX()          { return sizeX; }
    public int getSizeY()          { return sizeY; }
    public int getSizeZ()          { return Math.max(1, sizeZ); }
    public int getSizeC()          { return Math.max(1, channels.isEmpty() ? sizeC : channels.size()); }
    public int getSizeT()          { return Math.max(1, sizeT); }
    public int getPixelDepth()     { return pixelDepth; }
    public int getBitsPerPixel()   { return bitsPerPixel; }
    public boolean isLittleEndian(){ return littleEndian; }
    public String getAcquisitionDate() { return acquisitionDate; }
    public double getPhysicalSizeX()   { return physicalSizeX; }
    public double getPhysicalSizeY()   { return physicalSizeY; }
    public double getPhysicalSizeZ()   { return physicalSizeZ; }
    public List<Channel> getChannels() { return Collections.unmodifiableList(channels); }
    public Map<CZTKey, PixelBlock[]> getPlaneMap() { return Collections.unmodifiableMap(planeMap); }
    public int getBlocksPerPlane() { return blocksPerPlane; }
    public int getTotalPixelBlocks() { return pixelBlocks.size(); }

    public String getChannelName(int c) {
        if (c >= 0 && c < channels.size()) {
            String n = channels.get(c).name;
            return (n != null && !n.isEmpty()) ? n : "CH" + (c+1);
        }
        return "CH" + (c+1);
    }

    /** Summary string for display */
    public String getSummary() {
        return String.format("X=%d Y=%d Z=%d C=%d T=%d  depth=%d  bits=%d  blocks=%d",
            sizeX, sizeY, getSizeZ(), getSizeC(), getSizeT(),
            pixelDepth, bitsPerPixel, pixelBlocks.size());
    }

    // ─────────────────────────────────────────────────────────────
    //  Internals
    // ─────────────────────────────────────────────────────────────

    private void insertChannel(int index, Channel c) {
        while (index > channels.size()) channels.add(null);
        if (index == channels.size()) channels.add(c);
        else channels.set(index, c);
    }

    private RandomAccessFile getFile(String path) throws IOException {
        return openFiles.computeIfAbsent(path, p -> {
            try { return new RandomAccessFile(p, "r"); }
            catch (IOException ex) { throw new UncheckedIOException(ex); }
        });
    }

    private static int readIntLE(RandomAccessFile raf) throws IOException {
        byte[] b = new byte[4];
        raf.readFully(b);
        return (b[0]&0xFF) | ((b[1]&0xFF)<<8) | ((b[2]&0xFF)<<16) | ((b[3]&0xFF)<<24);
    }

    @Override
    public void close() throws IOException {
        for (RandomAccessFile raf : openFiles.values()) {
            try { raf.close(); } catch (IOException ignored) {}
        }
        openFiles.clear();
    }

    // ─────────────────────────────────────────────────────────────
    //  XML helpers
    // ─────────────────────────────────────────────────────────────

    private static String localName(Element el) {
        String tag = el.getTagName();
        int i = tag.lastIndexOf(':');
        return i >= 0 ? tag.substring(i+1) : tag;
    }

    /** First child element whose local name (after colon) matches */
    private static Element firstChild(Element root, String localName) {
        if (root == null) return null;
        NodeList nl = root.getChildNodes();
        for (int i = 0; i < nl.getLength(); i++) {
            if (!(nl.item(i) instanceof Element)) continue;
            Element el = (Element) nl.item(i);
            if (localName(el).equals(localName)) return el;
        }
        return null;
    }

    /** Deep search: first descendant matching local name */
    private static Element firstChildDeep(Element root, String localName) {
        if (root == null) return null;
        NodeList nl = root.getElementsByTagName("*");
        for (int i = 0; i < nl.getLength(); i++) {
            Element el = (Element) nl.item(i);
            if (localName(el).equals(localName)) return el;
        }
        return null;
    }

    /** Text content of first descendant with given local name */
    private static String textOf(Element root, String localName) {
        Element el = firstChildDeep(root, localName);
        if (el == null) return null;
        String t = el.getTextContent().trim();
        return t.isEmpty() ? null : t;
    }
}

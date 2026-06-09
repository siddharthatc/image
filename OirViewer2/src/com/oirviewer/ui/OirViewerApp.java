package com.oirviewer.ui;

import com.oirviewer.core.*;
import javax.swing.*;
import javax.swing.event.ChangeEvent;
import java.awt.*;
import java.awt.datatransfer.DataFlavor;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.*;
import java.util.List;
import java.util.concurrent.ExecutionException;

/**
 * Main OIR Viewer window.
 *
 * Window 1 (this): Full multi-dimensional raw data viewer.
 *   - Z-slider, T-slider
 *   - Per-channel false-colour buttons + composite mode
 *   - Min/Max brightness sliders + Auto-contrast
 *   - Zoom / pan / fit
 *   - Pixel value status bar
 *
 * Window 2: Thumbnail (separate JFrame, shown via "Thumbnail" button).
 */
public class OirViewerApp extends JFrame {

    // ── State ─────────────────────────────────────────────────────
    private OirParser parser;
    private String    openPath;
    private int       curZ = 0, curT = 0, curC = 0;
    private boolean   compositeMode = false;
    private int       winMin = 0, winMax = 65535;
    // Cache: short[channel][pixels], refreshed when Z or T changes
    private short[][] channelPlanes;

    // ── UI ────────────────────────────────────────────────────────
    private final ImageCanvas  canvas;
    private final InfoPanel    infoPanel;
    private final JLabel       statusBar;
    private final JLabel       titleBar;
    private final JSlider      zSlider, tSlider, minSlider, maxSlider;
    private final JLabel       zLabel,  tLabel,  minLabel,  maxLabel;
    private final JPanel       channelRow;
    private       ButtonGroup  channelGroup;
    private final ThumbnailWindow thumbWindow = new ThumbnailWindow();

    // ── Construction ─────────────────────────────────────────────
    public OirViewerApp() {
        super("OIR Viewer");
        setDefaultCloseOperation(EXIT_ON_CLOSE);

        // Status bar at the bottom
        statusBar = label("  Open an OIR file via File → Open or drag & drop",
                          11, new Color(100, 220, 100));

        // Title bar at the top
        titleBar = label("  No file loaded", 13, new Color(190, 200, 255));
        titleBar.setBorder(BorderFactory.createEmptyBorder(3, 6, 3, 6));

        canvas    = new ImageCanvas();
        infoPanel = new InfoPanel();

        zSlider   = slider(0, 0, 0);   zLabel   = label("Z: 0/0",        11, Color.WHITE);
        tSlider   = slider(0, 0, 0);   tLabel   = label("T: 0/0",        11, Color.WHITE);
        minSlider = slider(0, 0, 65535); minLabel = label("Min:0",        11, new Color(130, 200, 255));
        maxSlider = slider(65535, 0, 65535); maxLabel = label("Max:65535", 11, new Color(130, 200, 255));

        channelRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        channelRow.setOpaque(false);

        canvas.setPixelListener(new ImageCanvas.PixelListener() {
            @Override public void onPixel(int ix, int iy, int val) {
                statusBar.setText(String.format("  X=%d  Y=%d  Value=%d  |  Z=%d  T=%d  C=%s",
                    ix, iy, val, curZ, curT,
                    parser != null ? parser.getChannelName(curC) : String.valueOf(curC)));
            }
            @Override public void onLeave() {
                updateStatusSummary();
            }
        });

        buildLayout();
        buildMenu();
        wireListeners();
        setupDragDrop();

        setSize(1280, 820);
        setLocationRelativeTo(null);
        setVisible(true);
    }

    // ─────────────────────────────────────────────────────────────
    //  Layout
    // ─────────────────────────────────────────────────────────────
    private void buildLayout() {
        setLayout(new BorderLayout());
        getContentPane().setBackground(new Color(18, 18, 35));

        // ── Top bar ──────────────────────────────────────────────
        JPanel topBar = new JPanel(new BorderLayout());
        topBar.setBackground(new Color(25, 25, 50));
        topBar.setBorder(BorderFactory.createMatteBorder(0,0,1,0, new Color(50,50,80)));
        topBar.add(titleBar, BorderLayout.WEST);

        JPanel toolButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 2));
        toolButtons.setOpaque(false);
        JButton openBtn  = btn("📂 Open",     e -> openFile());
        JButton thumbBtn = btn("🖼 Thumbnail", e -> showThumbnail());
        JButton fitBtn   = btn("⊡ Fit",        e -> canvas.fitToWindow());
        JButton zInBtn   = btn("＋",           e -> canvas.zoomIn());
        JButton zOutBtn  = btn("－",           e -> canvas.zoomOut());
        JButton autoBtn  = btn("✦ Auto",       e -> applyAutoContrast());
        for (JButton b : new JButton[]{openBtn,thumbBtn,fitBtn,zOutBtn,zInBtn,autoBtn})
            toolButtons.add(b);
        topBar.add(toolButtons, BorderLayout.EAST);
        add(topBar, BorderLayout.NORTH);

        // ── Centre split ─────────────────────────────────────────
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, canvas, infoPanel);
        split.setResizeWeight(1.0);
        split.setDividerLocation(980);
        split.setBorder(null);
        add(split, BorderLayout.CENTER);

        // ── Bottom controls ──────────────────────────────────────
        JPanel bottom = new JPanel();
        bottom.setLayout(new BoxLayout(bottom, BoxLayout.Y_AXIS));
        bottom.setBackground(new Color(20, 20, 40));
        bottom.setBorder(BorderFactory.createEmptyBorder(4, 8, 2, 8));

        // Navigation
        JPanel navRow = row();
        navRow.add(zLabel); navRow.add(zSlider);
        navRow.add(Box.createHorizontalStrut(16));
        navRow.add(tLabel); navRow.add(tSlider);
        bottom.add(navRow);

        // Channels
        JPanel chRow = row();
        chRow.add(label("Channel: ", 11, Color.WHITE));
        chRow.add(channelRow);
        bottom.add(chRow);

        // Brightness
        JPanel bRow = row();
        bRow.add(label("Min: ", 11, Color.WHITE));
        bRow.add(minLabel); bRow.add(minSlider);
        bRow.add(Box.createHorizontalStrut(10));
        bRow.add(label("Max: ", 11, Color.WHITE));
        bRow.add(maxLabel); bRow.add(maxSlider);
        bottom.add(bRow);

        // Status
        JPanel sb = new JPanel(new BorderLayout());
        sb.setBackground(new Color(15, 15, 28));
        sb.setBorder(BorderFactory.createMatteBorder(1,0,0,0, new Color(40,40,70)));
        sb.add(statusBar, BorderLayout.WEST);
        bottom.add(sb);

        add(bottom, BorderLayout.SOUTH);
    }

    private void buildMenu() {
        JMenuBar mb = new JMenuBar();
        mb.setBackground(new Color(25, 25, 50));

        JMenu file = menu("File");
        JMenuItem open = new JMenuItem("Open OIR…");
        open.setAccelerator(KeyStroke.getKeyStroke('O', java.awt.event.InputEvent.CTRL_DOWN_MASK));
        open.addActionListener(e -> openFile());
        file.add(open);
        file.addSeparator();
        file.add(menuItem("Exit", e -> System.exit(0)));
        mb.add(file);

        JMenu view = menu("View");
        view.add(menuItem("Show Thumbnail",  e -> showThumbnail()));
        view.add(menuItem("Fit to Window",   e -> canvas.fitToWindow()));
        view.add(menuItem("Auto Contrast",   e -> applyAutoContrast()));
        mb.add(view);

        JMenu help = menu("Help");
        help.add(menuItem("About", e -> JOptionPane.showMessageDialog(this,
            "<html><b>OIR Viewer</b><br>Olympus Image Format Raw File Viewer<br><br>" +
            "Parser based on OME Bio-Formats OIRReader.java<br>" +
            "Supports OIR files from Olympus/Evident FluoView<br><br>" +
            "<b>Controls</b><br>" +
            "• Scroll wheel: zoom  •  Drag: pan  •  F: fit<br>" +
            "• Z / T sliders: navigate planes<br>" +
            "• CH buttons: individual channels<br>" +
            "• ⊕ Composite: additive color merge<br>" +
            "• ✦ Auto: auto-contrast current channel</html>",
            "About", JOptionPane.INFORMATION_MESSAGE)));
        mb.add(help);

        setJMenuBar(mb);
    }

    private void wireListeners() {
        zSlider.addChangeListener(e -> {
            if (parser == null) return;
            curZ = zSlider.getValue();
            zLabel.setText("Z: " + curZ + "/" + zSlider.getMaximum());
            loadPlanesAndRefresh();
        });
        tSlider.addChangeListener(e -> {
            if (parser == null) return;
            curT = tSlider.getValue();
            tLabel.setText("T: " + curT + "/" + tSlider.getMaximum());
            loadPlanesAndRefresh();
        });
        minSlider.addChangeListener(e -> {
            winMin = minSlider.getValue();
            if (winMin >= winMax) { winMax = winMin + 1; maxSlider.setValue(winMax); }
            minLabel.setText("" + winMin);
            renderAndDisplay();
        });
        maxSlider.addChangeListener(e -> {
            winMax = maxSlider.getValue();
            if (winMax <= winMin) { winMin = Math.max(0, winMax - 1); minSlider.setValue(winMin); }
            maxLabel.setText("" + winMax);
            renderAndDisplay();
        });
    }

    private void setupDragDrop() {
        setTransferHandler(new TransferHandler() {
            @Override public boolean canImport(TransferSupport s) {
                return s.isDataFlavorSupported(DataFlavor.javaFileListFlavor);
            }
            @SuppressWarnings("unchecked")
            @Override public boolean importData(TransferSupport s) {
                try {
                    List<File> files = (List<File>) s.getTransferable()
                        .getTransferData(DataFlavor.javaFileListFlavor);
                    if (!files.isEmpty()) loadFile(files.get(0).getAbsolutePath());
                    return true;
                } catch (Exception ex) { return false; }
            }
        });
    }

    // ─────────────────────────────────────────────────────────────
    //  File loading
    // ─────────────────────────────────────────────────────────────
    private void openFile() {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Open OIR File");
        fc.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter(
            "Olympus OIR files (*.oir)", "oir"));
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION)
            loadFile(fc.getSelectedFile().getAbsolutePath());
    }

    private void loadFile(String path) {
        statusBar.setText("  Parsing " + new File(path).getName() + " …");
        titleBar.setText("  Loading…");

        SwingWorker<OirParser, Void> worker = new SwingWorker<>() {
            @Override protected OirParser doInBackground() throws Exception {
                return new OirParser(path);
            }
            @Override protected void done() {
                try {
                    if (parser != null) try { parser.close(); } catch (Exception ignored){}
                    parser = get();
                    openPath = path;
                    onFileLoaded();
                } catch (ExecutionException ex) {
                    Throwable cause = ex.getCause();
                    statusBar.setText("  Error: " + cause.getMessage());
                    titleBar.setText("  Error");
                    JOptionPane.showMessageDialog(OirViewerApp.this,
                        "Could not open file:\n" + cause.getMessage(),
                        "Parse Error", JOptionPane.ERROR_MESSAGE);
                } catch (Exception ex) {
                    statusBar.setText("  Error: " + ex.getMessage());
                }
            }
        };
        worker.execute();
    }

    private void onFileLoaded() {
        curZ = 0; curT = 0; curC = 0; compositeMode = false;
        channelPlanes = null;

        int nz = parser.getSizeZ(), nt = parser.getSizeT(), nc = parser.getSizeC();
        String fname = new File(openPath).getName();

        // Title
        titleBar.setText(String.format("  %s   [X:%d Y:%d Z:%d C:%d T:%d]  %d-bit",
            fname, parser.getSizeX(), parser.getSizeY(), nz, nc, nt, parser.getBitsPerPixel()));

        // Z slider
        zSlider.setMaximum(Math.max(0, nz - 1));
        zSlider.setValue(0);
        zSlider.setEnabled(nz > 1);
        zLabel.setText("Z: 0/" + (nz - 1));

        // T slider
        tSlider.setMaximum(Math.max(0, nt - 1));
        tSlider.setValue(0);
        tSlider.setEnabled(nt > 1);
        tLabel.setText("T: 0/" + (nt - 1));

        // Channel buttons
        channelRow.removeAll();
        channelGroup = new ButtonGroup();
        for (int i = 0; i < nc; i++) {
            final int ci = i;
            String nm = parser.getChannelName(i);
            JToggleButton tb = new JToggleButton(nm);
            Color col = ImageRenderer.getChannelColor(i);
            styleChannelBtn(tb, col);
            tb.addActionListener(e -> { compositeMode = false; curC = ci; renderAndDisplay(); });
            channelGroup.add(tb);
            channelRow.add(tb);
            if (i == 0) tb.setSelected(true);
        }
        if (nc > 1) {
            JToggleButton comp = new JToggleButton("⊕ All");
            styleChannelBtn(comp, new Color(180, 180, 255));
            comp.addActionListener(e -> { compositeMode = true; renderAndDisplay(); });
            channelGroup.add(comp);
            channelRow.add(comp);
        }
        channelRow.revalidate(); channelRow.repaint();

        // Info panel
        infoPanel.update(parser, fname);

        // Load first planes + display
        loadPlanesAndRefresh();

        // Thumbnail in background
        SwingWorker<byte[], Void> thumbWorker = new SwingWorker<>() {
            @Override protected byte[] doInBackground() throws Exception {
                return readThumbnailFromFile(openPath);
            }
            @Override protected void done() {
                try {
                    byte[] bmp = get();
                    if (bmp != null) thumbWindow.setThumbnail(bmp, fname);
                } catch (Exception ignored) {}
            }
        };
        thumbWorker.execute();
    }

    // ─────────────────────────────────────────────────────────────
    //  Plane loading + rendering
    // ─────────────────────────────────────────────────────────────
    private void loadPlanesAndRefresh() {
        if (parser == null) return;
        int nc = parser.getSizeC();
        channelPlanes = new short[nc][];

        SwingWorker<short[][], Void> w = new SwingWorker<>() {
            @Override protected short[][] doInBackground() throws Exception {
                short[][] planes = new short[nc][];
                for (int c = 0; c < nc; c++) {
                    try { planes[c] = parser.readPlaneSamples(c, curZ, curT); }
                    catch (Exception e) { planes[c] = new short[parser.getSizeX() * parser.getSizeY()]; }
                }
                return planes;
            }
            @Override protected void done() {
                try {
                    channelPlanes = get();
                    applyAutoContrast();   // auto-contrast after loading new planes
                } catch (Exception ex) {
                    statusBar.setText("  Read error: " + ex.getMessage());
                }
            }
        };
        w.execute();
    }

    private void applyAutoContrast() {
        if (channelPlanes == null) return;
        short[] ref = channelPlanes[Math.min(curC, channelPlanes.length - 1)];
        if (ref == null) return;
        int[] mm = ImageRenderer.autoMinMax(ref);
        winMin = mm[0]; winMax = mm[1];
        // update sliders without re-triggering recursive render
        minSlider.removeChangeListener(minSlider.getChangeListeners()[0]);
        maxSlider.removeChangeListener(maxSlider.getChangeListeners()[0]);
        minSlider.setValue(winMin); maxSlider.setValue(winMax);
        minLabel.setText("" + winMin); maxLabel.setText("" + winMax);
        // re-wire
        minSlider.addChangeListener(e -> {
            winMin = minSlider.getValue();
            if (winMin >= winMax) { winMax = winMin+1; maxSlider.setValue(winMax); }
            minLabel.setText("" + winMin); renderAndDisplay();
        });
        maxSlider.addChangeListener(e -> {
            winMax = maxSlider.getValue();
            if (winMax <= winMin) { winMin = Math.max(0, winMax-1); minSlider.setValue(winMin); }
            maxLabel.setText("" + winMax); renderAndDisplay();
        });
        renderAndDisplay();
    }

    private void renderAndDisplay() {
        if (parser == null || channelPlanes == null) return;
        int w = parser.getSizeX(), h = parser.getSizeY();
        if (w <= 0 || h <= 0) return;

        BufferedImage img;
        short[] rawForCursor;

        if (compositeMode) {
            int nc = parser.getSizeC();
            BufferedImage[] imgs = new BufferedImage[nc];
            for (int c = 0; c < nc; c++) {
                short[] px = (c < channelPlanes.length) ? channelPlanes[c] : null;
                if (px == null) continue;
                int[] mm = ImageRenderer.autoMinMax(px);
                imgs[c] = ImageRenderer.renderChannel(px, w, h, mm[0], mm[1], c);
            }
            img = ImageRenderer.composite(imgs);
            rawForCursor = channelPlanes[0];
        } else {
            int c = Math.min(curC, channelPlanes.length - 1);
            short[] px = channelPlanes[c];
            if (px == null) return;
            img = ImageRenderer.renderGray(px, w, h, winMin, winMax);
            rawForCursor = px;
        }

        canvas.setImage(img, rawForCursor, w, h);
        updateStatusSummary();
    }

    private void updateStatusSummary() {
        if (parser == null) return;
        statusBar.setText(String.format(
            "  %s  |  Z=%d/%d  T=%d/%d  C=%s  |  %dx%d  |  %d-bit  |  blocks=%d",
            new File(openPath).getName(),
            curZ, parser.getSizeZ()-1,
            curT, parser.getSizeT()-1,
            compositeMode ? "ALL" : parser.getChannelName(curC),
            parser.getSizeX(), parser.getSizeY(),
            parser.getBitsPerPixel(),
            parser.getTotalPixelBlocks()));
    }

    // ─────────────────────────────────────────────────────────────
    //  Thumbnail
    // ─────────────────────────────────────────────────────────────
    private void showThumbnail() { thumbWindow.setVisible(true); }

    /**
     * Read the BMP thumbnail from the OIR file.
     * OIR stores it in a block of type 2, preceded by int(length), int(2).
     * We scan for it: look for int where next-int == 2 and the data starts with "BM" (BMP magic).
     */
    private byte[] readThumbnailFromFile(String path) {
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(path, "r")) {
            raf.seek(16);
            long len = raf.length();
            while (raf.getFilePointer() + 8 < len) {
                long pos = raf.getFilePointer();
                int blockLen = readIntLE(raf);
                int blockType = readIntLE(raf);
                if (blockType == 2 && blockLen > 4 && pos + blockLen < len) {
                    // BMP block — skip 4-byte "BMP " prefix if present
                    byte[] data = new byte[blockLen];
                    raf.readFully(data);
                    int start = 0;
                    if (data.length > 4 && data[0]=='B' && data[1]=='M' && data[2]=='P' && data[3]==' ')
                        start = 4;
                    if (data.length > start + 2 && data[start]=='B' && data[start+1]=='M')
                        return Arrays.copyOfRange(data, start, data.length);
                }
                // skip block: go to next
                if (blockLen > 0 && blockType != 2) {
                    try { raf.skipBytes(blockLen); } catch (Exception e) { break; }
                } else {
                    break;
                }
            }
        } catch (Exception e) { /* not critical */ }
        return null;
    }

    private static int readIntLE(java.io.RandomAccessFile raf) throws java.io.IOException {
        int b0 = raf.read(), b1 = raf.read(), b2 = raf.read(), b3 = raf.read();
        return b0 | (b1<<8) | (b2<<16) | (b3<<24);
    }

    // ─────────────────────────────────────────────────────────────
    //  UI helpers
    // ─────────────────────────────────────────────────────────────
    private static JLabel label(String t, int sz, Color c) {
        JLabel l = new JLabel(t);
        l.setFont(new Font("SansSerif", Font.PLAIN, sz));
        l.setForeground(c);
        return l;
    }
    private static JSlider slider(int val, int min, int max) {
        JSlider s = new JSlider(min, Math.max(min, max), val);
        s.setBackground(new Color(20, 20, 40));
        s.setForeground(Color.WHITE);
        s.setPreferredSize(new Dimension(180, 26));
        s.setOpaque(false);
        return s;
    }
    private static JPanel row() {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 1));
        p.setOpaque(false);
        return p;
    }
    private static JButton btn(String text, java.awt.event.ActionListener al) {
        JButton b = new JButton(text);
        b.setBackground(new Color(45, 45, 85));
        b.setForeground(Color.WHITE);
        b.setFont(new Font("SansSerif", Font.BOLD, 12));
        b.setFocusPainted(false);
        b.setBorder(BorderFactory.createEmptyBorder(4, 10, 4, 10));
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.addActionListener(al);
        return b;
    }
    private static JMenu menu(String t) {
        JMenu m = new JMenu(t); m.setForeground(Color.WHITE); return m;
    }
    private static JMenuItem menuItem(String t, java.awt.event.ActionListener al) {
        JMenuItem m = new JMenuItem(t); m.addActionListener(al); return m;
    }
    private static KeyStroke KeyStroke(char key, int mod) {
        return javax.swing.KeyStroke.getKeyStroke(key, mod);
    }
    private static void styleChannelBtn(JToggleButton b, Color col) {
        b.setForeground(col);
        b.setBackground(new Color(35, 35, 65));
        b.setFont(new Font("SansSerif", Font.BOLD, 11));
        b.setFocusPainted(false);
        b.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(col.darker(), 1),
            BorderFactory.createEmptyBorder(3, 8, 3, 8)));
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.addChangeListener((ChangeEvent e) ->
            b.setBackground(b.isSelected() ? col.darker().darker() : new Color(35, 35, 65)));
    }

    // ─────────────────────────────────────────────────────────────
    //  Entry point
    // ─────────────────────────────────────────────────────────────
    public static void main(String[] args) {
        // Dark Swing defaults
        try { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); }
        catch (Exception ignored) {}
        UIManager.put("Panel.background",   new Color(20, 20, 40));
        UIManager.put("Label.foreground",   Color.WHITE);
        UIManager.put("Button.background",  new Color(45, 45, 85));
        UIManager.put("Button.foreground",  Color.WHITE);
        UIManager.put("MenuBar.background", new Color(25, 25, 50));
        UIManager.put("Menu.foreground",    Color.WHITE);
        UIManager.put("MenuItem.background",new Color(25, 25, 50));
        UIManager.put("MenuItem.foreground",Color.WHITE);

        SwingUtilities.invokeLater(OirViewerApp::new);
    }
}

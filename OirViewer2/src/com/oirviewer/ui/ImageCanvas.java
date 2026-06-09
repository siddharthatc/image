package com.oirviewer.ui;

import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;

/**
 * Zoomable / pannable image canvas.
 * - Mouse wheel: zoom centered on cursor
 * - Click-drag: pan
 * - Fires pixel-coordinate callbacks via PixelListener
 */
public class ImageCanvas extends JPanel {

    public interface PixelListener {
        void onPixel(int imgX, int imgY, int rawValue);
        void onLeave();
    }

    private BufferedImage image;
    private short[]       rawPixels;
    private int           imgW, imgH;

    private double zoom  = 1.0;
    private int    panX  = 0, panY = 0;
    private int    dragX0, dragY0, panX0, panY0;

    private PixelListener pixelListener;

    // ─────────────────────────────────────────────────────────────
    public ImageCanvas() {
        setBackground(new Color(15, 15, 28));
        setFocusable(true);

        // Zoom
        addMouseWheelListener(e -> {
            double factor = e.getWheelRotation() < 0 ? 1.15 : 1.0 / 1.15;
            double oldZoom = zoom;
            zoom = Math.max(0.02, Math.min(64.0, zoom * factor));
            int mx = e.getX(), my = e.getY();
            panX = (int)(mx - (mx - panX) * (zoom / oldZoom));
            panY = (int)(my - (my - panY) * (zoom / oldZoom));
            repaint();
        });

        // Pan + pixel readout
        MouseAdapter ma = new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) {
                requestFocusInWindow();
                dragX0 = e.getX(); dragY0 = e.getY();
                panX0 = panX; panY0 = panY;
            }
            @Override public void mouseDragged(MouseEvent e) {
                panX = panX0 + (e.getX() - dragX0);
                panY = panY0 + (e.getY() - dragY0);
                repaint();
            }
            @Override public void mouseMoved(MouseEvent e) {
                if (image == null || rawPixels == null || pixelListener == null) return;
                int ix = (int)((e.getX() - panX) / zoom);
                int iy = (int)((e.getY() - panY) / zoom);
                if (ix >= 0 && iy >= 0 && ix < imgW && iy < imgH) {
                    int idx = iy * imgW + ix;
                    if (idx < rawPixels.length)
                        pixelListener.onPixel(ix, iy, rawPixels[idx] & 0xFFFF);
                } else {
                    pixelListener.onLeave();
                }
            }
            @Override public void mouseExited(MouseEvent e) {
                if (pixelListener != null) pixelListener.onLeave();
            }
        };
        addMouseListener(ma);
        addMouseMotionListener(ma);

        // Keyboard zoom
        addKeyListener(new KeyAdapter() {
            @Override public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_EQUALS || e.getKeyCode() == KeyEvent.VK_PLUS)  zoomIn();
                if (e.getKeyCode() == KeyEvent.VK_MINUS)  zoomOut();
                if (e.getKeyCode() == KeyEvent.VK_F)      fitToWindow();
            }
        });
    }

    // ─────────────────────────────────────────────────────────────

    public void setImage(BufferedImage img, short[] raw, int w, int h) {
        this.image = img;
        this.rawPixels = raw;
        this.imgW = w;
        this.imgH = h;
        fitToWindow();
    }

    public void updateImage(BufferedImage img) {
        this.image = img;
        repaint();
    }

    public void setPixelListener(PixelListener l) { this.pixelListener = l; }

    public void fitToWindow() {
        if (image == null) return;
        int pw = getWidth() > 0 ? getWidth() : 900;
        int ph = getHeight() > 0 ? getHeight() : 700;
        double sx = (double) pw / image.getWidth();
        double sy = (double) ph / image.getHeight();
        zoom = Math.min(sx, sy) * 0.96;
        panX = (int)((pw - image.getWidth() * zoom) / 2.0);
        panY = (int)((ph - image.getHeight() * zoom) / 2.0);
        repaint();
    }

    public void zoomIn()  { zoom = Math.min(64, zoom * 1.25); repaint(); }
    public void zoomOut() { zoom = Math.max(0.02, zoom / 1.25); repaint(); }

    // ─────────────────────────────────────────────────────────────

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        if (image == null) {
            g.setColor(new Color(70, 70, 110));
            String msg = "Open an OIR file  (File → Open  or  drag & drop)";
            FontMetrics fm = g.getFontMetrics();
            g.drawString(msg, (getWidth() - fm.stringWidth(msg)) / 2, getHeight() / 2);
            return;
        }
        Graphics2D g2 = (Graphics2D) g;
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
            zoom < 1.0 ? RenderingHints.VALUE_INTERPOLATION_BILINEAR
                       : RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        AffineTransform at = AffineTransform.getTranslateInstance(panX, panY);
        at.scale(zoom, zoom);
        g2.drawImage(image, at, null);

        // zoom overlay
        g2.setColor(new Color(255, 255, 255, 160));
        g2.setFont(new Font("Monospaced", Font.PLAIN, 11));
        g2.drawString(String.format("%.0f%%", zoom * 100), 6, getHeight() - 6);
    }
}

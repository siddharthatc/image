package com.oirviewer.ui;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;

public class ThumbnailWindow extends JFrame {

    private final JLabel imageLabel;
    private final JLabel infoLabel;

    public ThumbnailWindow() {
        super("Thumbnail");
        setDefaultCloseOperation(HIDE_ON_CLOSE);
        getContentPane().setBackground(new Color(15, 15, 28));
        setLayout(new BorderLayout(0, 4));

        imageLabel = new JLabel("No thumbnail available", SwingConstants.CENTER);
        imageLabel.setForeground(new Color(160, 160, 200));
        imageLabel.setBackground(new Color(15, 15, 28));
        imageLabel.setOpaque(true);
        imageLabel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        infoLabel = new JLabel("", SwingConstants.CENTER);
        infoLabel.setFont(new Font("Monospaced", Font.PLAIN, 11));
        infoLabel.setForeground(new Color(120, 200, 120));
        infoLabel.setBackground(new Color(15, 15, 28));
        infoLabel.setOpaque(true);
        infoLabel.setBorder(BorderFactory.createEmptyBorder(4, 8, 6, 8));

        add(imageLabel, BorderLayout.CENTER);
        add(infoLabel,  BorderLayout.SOUTH);
        setSize(420, 380);
        setLocationRelativeTo(null);
    }

    public void setThumbnail(byte[] bmpBytes, String filename) {
        setTitle("Thumbnail — " + filename);
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(bmpBytes));
            if (img != null) {
                // Scale to fit ≈ 400 px wide
                int maxW = 400;
                int dw = Math.min(img.getWidth(), maxW);
                int dh = img.getHeight() * dw / img.getWidth();
                imageLabel.setIcon(new ImageIcon(img.getScaledInstance(dw, dh, Image.SCALE_SMOOTH)));
                imageLabel.setText(null);
                infoLabel.setText(img.getWidth() + " × " + img.getHeight()
                    + " px  ·  Embedded BMP preview  ·  " + bmpBytes.length + " bytes");
                pack();
                return;
            }
        } catch (Exception e) { /* fall through */ }
        imageLabel.setIcon(null);
        imageLabel.setText("Thumbnail decode failed  (" + bmpBytes.length + " bytes)");
        infoLabel.setText("Raw BMP data — may lack file header");
    }
}

package com.oirviewer.ui;

import com.oirviewer.core.*;
import javax.swing.*;
import javax.swing.tree.*;
import java.awt.*;

public class InfoPanel extends JPanel {

    private final DefaultMutableTreeNode root;
    private final JTree  tree;
    private final JLabel debugLabel;

    public InfoPanel() {
        setLayout(new BorderLayout(0, 4));
        setBackground(new Color(20, 20, 38));
        setPreferredSize(new Dimension(270, 0));

        root = new DefaultMutableTreeNode("No file");
        tree = new JTree(root);
        tree.setRootVisible(true);
        tree.setBackground(new Color(22, 22, 42));
        tree.setForeground(new Color(200, 210, 240));
        tree.setFont(new Font("Monospaced", Font.PLAIN, 11));
        DefaultTreeCellRenderer rend = (DefaultTreeCellRenderer) tree.getCellRenderer();
        rend.setBackgroundNonSelectionColor(new Color(22, 22, 42));
        rend.setTextNonSelectionColor(new Color(200, 210, 240));
        rend.setLeafIcon(null); rend.setClosedIcon(null); rend.setOpenIcon(null);

        debugLabel = new JLabel(" ");
        debugLabel.setFont(new Font("Monospaced", Font.PLAIN, 10));
        debugLabel.setForeground(new Color(120, 180, 120));
        debugLabel.setBackground(new Color(15, 15, 28));
        debugLabel.setOpaque(true);
        debugLabel.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));

        JLabel title = new JLabel("  File Info", SwingConstants.LEFT);
        title.setFont(new Font("SansSerif", Font.BOLD, 12));
        title.setForeground(new Color(180, 200, 255));
        title.setBackground(new Color(30, 30, 60));
        title.setOpaque(true);
        title.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 4));

        add(title, BorderLayout.NORTH);
        add(new JScrollPane(tree), BorderLayout.CENTER);
        add(debugLabel, BorderLayout.SOUTH);
    }

    public void update(OirParser p, String filename) {
        root.removeAllChildren();
        root.setUserObject(filename);

        addNode(root, "X: " + p.getSizeX() + " px");
        addNode(root, "Y: " + p.getSizeY() + " px");
        addNode(root, "Z: " + p.getSizeZ() + " slices");
        addNode(root, "C: " + p.getSizeC() + " channels");
        addNode(root, "T: " + p.getSizeT() + " timepoints");
        addNode(root, "Depth: " + p.getPixelDepth() + " bytes/px");
        addNode(root, "Bits: " + p.getBitsPerPixel());
        if (p.getPhysicalSizeX() > 0) {
            addNode(root, String.format("PhysX: %.4f µm", p.getPhysicalSizeX()));
            addNode(root, String.format("PhysY: %.4f µm", p.getPhysicalSizeY()));
        }
        if (!p.getAcquisitionDate().isEmpty()) addNode(root, "Date: " + p.getAcquisitionDate());

        if (!p.getChannels().isEmpty()) {
            DefaultMutableTreeNode chRoot = new DefaultMutableTreeNode("Channels");
            for (int i = 0; i < p.getChannels().size(); i++) {
                OirParser.Channel c = p.getChannels().get(i);
                String nm = (c.name != null && !c.name.isEmpty()) ? c.name : "CH"+(i+1);
                StringBuilder sb = new StringBuilder(nm);
                if (c.emissionWavelength != null)
                    sb.append(String.format(" [%.0f nm]", c.emissionWavelength));
                chRoot.add(new DefaultMutableTreeNode(sb.toString()));
            }
            root.add(chRoot);
        }

        DefaultMutableTreeNode dbg = new DefaultMutableTreeNode("Raw parse info");
        dbg.add(new DefaultMutableTreeNode("Pixel blocks: " + p.getTotalPixelBlocks()));
        dbg.add(new DefaultMutableTreeNode("Blocks/plane: " + p.getBlocksPerPlane()));
        dbg.add(new DefaultMutableTreeNode("Planes indexed: " + p.getPlaneMap().size()));
        root.add(dbg);

        ((DefaultTreeModel) tree.getModel()).reload();
        for (int i = 0; i < tree.getRowCount(); i++) tree.expandRow(i);

        debugLabel.setText("  " + p.getSummary());
    }

    private void addNode(DefaultMutableTreeNode parent, String text) {
        parent.add(new DefaultMutableTreeNode(text));
    }
}

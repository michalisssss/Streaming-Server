package com.streaming.streamingclient;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.util.List;
import java.util.logging.*;


// GUI for Streaming Client
public class ClientGUI extends JFrame {
    private static final Logger LOGGER = Logger.getLogger("ClientGUI");
    private JComboBox<String> formatBox;
    private JComboBox<String> protocolBox;
    private JCheckBox cacheCheckBox;
    private JCheckBox recordCheckBox;
    private JCheckBox adaptiveCheckBox;
    private JCheckBox secureCheckBox;
    private JCheckBox loadBalancerCheckBox;
    private JList<String> videoList;
    private DefaultListModel<String> listModel;
    private JLabel speedLabel;
    private JLabel statusLabel;
    private JButton getVideosBtn;
    private JButton playBtn;
    private JButton speedBtn;

    private double currentSpeed = 0;

    public ClientGUI() {
        setTitle("Streaming Client");
        setSize(750, 600);
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);

        // Set up logging to a file
        try {
            FileHandler fh = new FileHandler("client.log", true);
            fh.setFormatter(new SimpleFormatter()); // simple format - not xml
            LOGGER.addHandler(fh);                  // messages go both to client.log and to console
        } catch (Exception e) {
            System.out.println("Could not create log file");
        }

        JPanel mainPanel = new JPanel(new BorderLayout(5, 5));

        // Top panel - settings
        JPanel topPanel = new JPanel();
        topPanel.setLayout(new BoxLayout(topPanel, BoxLayout.Y_AXIS));
        topPanel.setBorder(BorderFactory.createTitledBorder("Settings"));

        // Format selection
        JPanel formatRow = new JPanel(new FlowLayout(FlowLayout.LEFT));
        formatRow.add(new JLabel("Format:"));
        formatBox = new JComboBox<>(new String[]{"mp4", "mkv", "avi"});
        formatRow.add(formatBox);
        topPanel.add(formatRow);

        // Protocol selection
        JPanel protocolRow = new JPanel(new FlowLayout(FlowLayout.LEFT));
        protocolRow.add(new JLabel("Protocol:"));
        protocolBox = new JComboBox<>(new String[]{"Auto", "TCP", "UDP", "RTP/UDP"});
        protocolRow.add(protocolBox);
        topPanel.add(protocolRow);

        // Cache checkbox
        JPanel cacheRow = new JPanel(new FlowLayout(FlowLayout.LEFT));
        cacheRow.add(new JLabel("Cache:"));
        cacheCheckBox = new JCheckBox();
        cacheRow.add(cacheCheckBox);
        topPanel.add(cacheRow);

        // Recording checkbox
        JPanel recordRow = new JPanel(new FlowLayout(FlowLayout.LEFT));
        recordRow.add(new JLabel("Record Video:"));
        recordCheckBox = new JCheckBox();
        recordRow.add(recordCheckBox);
        topPanel.add(recordRow);

        // Adaptive streaming checkbox
        JPanel adaptiveRow = new JPanel(new FlowLayout(FlowLayout.LEFT));
        adaptiveRow.add(new JLabel("Adaptive Streaming:"));
        adaptiveCheckBox = new JCheckBox();
        adaptiveRow.add(adaptiveCheckBox);
        topPanel.add(adaptiveRow);

        // SSL checkbox
        JPanel secureRow = new JPanel(new FlowLayout(FlowLayout.LEFT));
        secureRow.add(new JLabel("Secure Mode (SSL):"));
        secureCheckBox = new JCheckBox();
        secureRow.add(secureCheckBox);
        topPanel.add(secureRow);

        // Load balancer checkbox
        JPanel lbRow = new JPanel(new FlowLayout(FlowLayout.LEFT));
        lbRow.add(new JLabel("Load Balancer:"));
        loadBalancerCheckBox = new JCheckBox();
        lbRow.add(loadBalancerCheckBox);
        topPanel.add(lbRow);

        mainPanel.add(topPanel, BorderLayout.NORTH);

        // Center - video list
        listModel = new DefaultListModel<>();
        videoList = new JList<>(listModel);
        videoList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        JScrollPane scrollPane = new JScrollPane(videoList);
        scrollPane.setBorder(BorderFactory.createTitledBorder("Available Videos"));
        mainPanel.add(scrollPane, BorderLayout.CENTER);

        // Bottom - status & buttons
        JPanel bottomPanel = new JPanel(new BorderLayout());

        JPanel statusPanel = new JPanel(new GridLayout(2, 1));
        speedLabel = new JLabel("Speed: not measured");
        statusLabel = new JLabel("Status: Ready");
        statusPanel.add(speedLabel);
        statusPanel.add(statusLabel);

        JPanel buttonPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        speedBtn = new JButton("Test Speed");
        getVideosBtn = new JButton("Get Videos");
        playBtn = new JButton("Play");

        // Listeners for the buttons
        speedBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                measureSpeed();
            }
        });
        getVideosBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                getVideos();
            }
        });
        playBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                playVideo();
            }
        });

        getVideosBtn.setEnabled(false);
        playBtn.setEnabled(false);

        buttonPanel.add(speedBtn);
        buttonPanel.add(getVideosBtn);
        buttonPanel.add(playBtn);

        bottomPanel.add(statusPanel, BorderLayout.CENTER);
        bottomPanel.add(buttonPanel, BorderLayout.SOUTH);
        mainPanel.add(bottomPanel, BorderLayout.SOUTH);

        add(mainPanel);

        // Automatically measure speed on startup
        measureSpeed();
        setVisible(true);
    }

    // Starts a background speed test and updates the UI when done
    private void measureSpeed() {
        statusLabel.setText("Testing speed...");
        speedBtn.setEnabled(false);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    double speed = SpeedTest.measure();
                    currentSpeed = speed;
                    SwingUtilities.invokeLater(new Runnable() { // Event Dispatch Thread
                        @Override
                        public void run() {
                            speedLabel.setText(String.format("Speed: %.2f Mbps", speed));
                            statusLabel.setText("Ready - Select format and click Get Videos");
                            speedBtn.setEnabled(true);
                            getVideosBtn.setEnabled(true);
                        }
                    });
                    LOGGER.info("Speed measured: " + speed + " Mbps");
                } catch (Exception ex) {
                    LOGGER.log(Level.WARNING, "Speed test failed", ex);
                    SwingUtilities.invokeLater(new Runnable() { // Event Dispatch Thread
                        @Override
                        public void run() {
                            statusLabel.setText("Speed test failed");
                            speedBtn.setEnabled(true);
                            getVideosBtn.setEnabled(true);
                            currentSpeed = 2.0;   // fallback speed
                        }
                    });
                }
            }
        }).start();
    }

    // Retrieves the list of videos suitable for the measured speed and chosen format from the server
    private void getVideos() {
        if (currentSpeed == 0) {
            JOptionPane.showMessageDialog(this, "Please test speed first!");
            return;
        }
        statusLabel.setText("Getting videos...");
        getVideosBtn.setEnabled(false);
        
        final String format = (String) formatBox.getSelectedItem();
        final boolean useSSL = secureCheckBox.isSelected();
        final boolean useLB = loadBalancerCheckBox.isSelected();

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    ServerConnection conn = new ServerConnection();
                    conn.setUseLoadBalancer(useLB);
                    List<String> videos = conn.requestVideos(currentSpeed, format, useSSL);
                    SwingUtilities.invokeLater(new Runnable() {
                        @Override
                        public void run() {
                            listModel.clear();           // clearing old list
                            for (String v : videos) {
                                listModel.addElement(v); // adding new videos to list
                            }
                            // showing state and video count
                            String mode = "";
                            if(useSSL) mode += " (SSL)";
                            if(useLB) mode += " (LB)";
                            if(mode.isEmpty()) mode = " (Direct)";
                            statusLabel.setText("Found " + videos.size() + " videos" + mode);
                            getVideosBtn.setEnabled(true);
                            playBtn.setEnabled(videos.size() > 0); // if there are videos then play
                        }
                    });
                } catch (Exception ex) {
                    LOGGER.log(Level.WARNING, "Error fetching videos", ex);
                    SwingUtilities.invokeLater(new Runnable() {
                        @Override
                        public void run() {
                            statusLabel.setText("Error: " + ex.getMessage());
                            getVideosBtn.setEnabled(true);
                        }
                    });
                }
            }
        }).start();
    }

    // Gathers user selections and starts the video playback in a new thread
    private void playVideo() {
        String selected = videoList.getSelectedValue();
        if (selected == null) {
            JOptionPane.showMessageDialog(this, "Please select a video first!");
            return;
        }

        String protocol = (String) protocolBox.getSelectedItem();
        boolean useCache = cacheCheckBox.isSelected();
        boolean record = recordCheckBox.isSelected();
        boolean adaptive = adaptiveCheckBox.isSelected();
        boolean secure = secureCheckBox.isSelected();
        boolean useLB = loadBalancerCheckBox.isSelected();

        // Autoselect protocol based on resolution
        if (protocol.equals("Auto")) {
            if (selected.contains("240p")) protocol = "TCP";
            if (selected.contains("360p") || selected.contains("480p")) protocol = "UDP";
            if (selected.contains("720p") || selected.contains("1080p")) protocol = "RTP/UDP";   
            statusLabel.setText("Auto selected protocol: " + protocol);
        }

        final String finalProtocol = protocol;

        String msg = "Play: " + selected + "\nProtocol: " + finalProtocol;
        if(useCache) msg += "\nUsing cache";
        if(record) msg += "\nRecording";
        if(adaptive) msg += "\nAdaptive streaming";
        if(secure) msg += "\nSecure mode";
        if(useLB) msg += "\nLoad Balancer enabled";

        if (JOptionPane.showConfirmDialog(this, msg, "Confirm", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
            statusLabel.setText("Playing...");
            playBtn.setEnabled(false);

            VideoReceiver receiver = new VideoReceiver(selected, finalProtocol, useCache, record, adaptive, secure, useLB, currentSpeed);
            new Thread(receiver).start();

            // Reenable the Play button after a short delay
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(5000);
                    } catch (InterruptedException e) {
                        LOGGER.fine("Play button reenable interrupted");
                        Thread.currentThread().interrupt();
                    }
                    SwingUtilities.invokeLater(new Runnable() {
                        @Override
                        public void run() {
                            playBtn.setEnabled(true);
                            statusLabel.setText("Ready");
                        }
                    });
                }
            }).start();
        }
    }
}
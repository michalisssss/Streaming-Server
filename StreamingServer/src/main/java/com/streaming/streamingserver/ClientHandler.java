package com.streaming.streamingserver;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.List;
import java.util.logging.*;

// Handles client connection
public class ClientHandler implements Runnable {
    private static final Logger LOGGER = Logger.getLogger("ClientHandler");
    private Socket socket;
    private VideoManager manager;
    private static int nextPort = 6000; // Port pool for streaming

    public ClientHandler(Socket socket, VideoManager manager) {
        this.socket = socket;
        this.manager = manager;
    }

    @Override
    public void run() {
        // Each client connection runs in its own thread
        try (BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream()));
             PrintWriter out = new PrintWriter(socket.getOutputStream(), true)) {
            
            // Read the first line to determine the request type
            String firstLine = in.readLine();
            if (firstLine == null) return;
            LOGGER.info("ClientHandler received: " + firstLine);

            // Video list request
            try {
                double speed = Double.parseDouble(firstLine); // first line - speed
                String format = in.readLine(); // second line - desired format
                LOGGER.info("Video list request: speed=" + speed + ", format=" + format);
                List<VideoFile> videos = manager.getVideosForSpeed(speed, format);
                for (VideoFile v : videos) {
                    out.println(v.getName());
                }
                out.println("END"); // marker to signal end of list
                return;
            } catch (NumberFormatException e) {
                // Not a speed value
            }

            // Statistics report (sent when client finishes playback)
            if (firstLine.startsWith("STATS_END:")) {
                String[] parts = firstLine.substring(10).split(":"); // Subtracts STATS_END:
                // logs host address, video name and duration
                if (parts.length >= 2) StatisticsLogger.logEnd(socket.getInetAddress().getHostAddress(), parts[0], Double.parseDouble(parts[1])); 
                return;
            }

            // Adaptive streaming switch request
            if (firstLine.startsWith("SWITCH:")) {
                String newVideo = firstLine.substring(7); // Subtracts SWITCH:
                String protocol = in.readLine();
                LOGGER.info("SWITCH requested: " + newVideo + " via " + protocol);
                handlePlayback(out, newVideo, protocol);
                return;
            }

            // Normal playback request (video filename contains resolution)
            if (firstLine.contains("240p") || firstLine.contains("360p") || firstLine.contains("480p") || firstLine.contains("720p") ||firstLine.contains("1080p")) {
                String videoName = firstLine;
                String protocol = in.readLine(); // TCP, UDP, or RTP/UDP
                LOGGER.info("Playback request: " + videoName + " via " + protocol);
                handlePlayback(out, videoName, protocol);
                return;
            }
            
            // Unknown request format
            LOGGER.info("Unknown request: " + firstLine);

        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Client error", e);
        }
    }

    // Starts appropriate streaming process and informs client
    private void handlePlayback(PrintWriter out, String videoName, String protocol) {
        try {
            if (protocol.equals("RTP/UDP")) {
                // RTP needs two consecutive ports
                int basePort = getNextRtpPort();
                
                // Start stream (creates the SDP file and opens RTP sockets)
                Streamer streamer = new Streamer(videoName);
                streamer.startStream(protocol, basePort);
  
                waitForSdp(basePort); // Wait for the SDP file to be written
                
                // Tell client that streaming is ready and to send the SDP file
                out.println("STREAM_STARTING:" + basePort);
                sendSdp(out, basePort);
            } else if (protocol.equals("TCP")) {
                // server must start listening before client connects
                int port = getNextPort();
                Streamer streamer = new Streamer(videoName);
                streamer.startStream(protocol, port);
                
                // tell client to connect
                out.println("STREAM_STARTING:" + port);
            } else {
                // client must start listening first - send port before streaming
                int port = getNextPort();
                out.println("STREAM_STARTING:" + port);

                // Small delay to ensure client is ready before server starts sending
                try { 
                    Thread.sleep(1000); 
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    LOGGER.fine("UDP delay interrupted");
                }
                // Start pushing stream data to client
                Streamer streamer = new Streamer(videoName);
                streamer.startStream(protocol, port);
            }

            // Log playback start for statistics
            StatisticsLogger.logStart(
                socket.getInetAddress().getHostAddress(),
                videoName, protocol, getResolutionFromName(videoName)
            );
        } catch (Exception e) {
            LOGGER.log(Level.SEVERE, "Error starting stream", e);
            out.println("ERROR:" + e.getMessage());
        }
    }

    // Wait up to 10 seconds for the SDP file to appear
    private void waitForSdp(int port) {
        String sdpPath = "videos/stream_" + port + ".sdp";
        for (int i = 0; i < 20; i++) { // 20ms * 500ms = 10 seconds
            if (new File(sdpPath).exists()) break; // SDP file is ready
            try { 
                Thread.sleep(500);
            } catch (InterruptedException e) {
                LOGGER.fine("SDP wait interrupted");
                break;
            }
        }
    }

    // Send SDP file contents to the client
    private void sendSdp(PrintWriter out, int port) throws IOException {
        String sdpPath = "videos/stream_" + port + ".sdp";
        Path path = Paths.get(sdpPath);
        if (Files.exists(path)) {
            List<String> lines = Files.readAllLines(path);
            for (String line : lines) {
                out.println(line);
            }
        }
        out.println("END_SDP");
    }

    // Thread-safe port allocation for TCP/UDP streams
    private static synchronized int getNextPort() {
        int port = nextPort;
        nextPort++;
        if (nextPort > 7000) nextPort = 6000;
        return port;
    }

    // Thread-safe port allocation for RTP streams (needs two consecutive ports - video + audio)
    private static synchronized int getNextRtpPort() {
        if (nextPort % 2 != 0) nextPort++; // ensure even port for RTP video
        int port = nextPort;
        nextPort += 4;                     // jump to avoid collision with the next RTP stream (video + info + audio + info)
        if (nextPort > 7000) nextPort = 6000;
        return port; // Returns an even port
    }

    // Extracts resolution from filename
    private int getResolutionFromName(String name) {
        if (name.contains("1080p")) return 1080;
        if (name.contains("720p")) return 720;
        if (name.contains("480p")) return 480;
        if (name.contains("360p")) return 360;
        return 240;
    }
}
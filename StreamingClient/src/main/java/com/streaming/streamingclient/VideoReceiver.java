package com.streaming.streamingclient;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.logging.*;

// Receives and plays a video stream from the server
public class VideoReceiver implements Runnable {
    private static final Logger LOGGER = Logger.getLogger("VideoReceiver");
    private static final String CACHE_DIR = "cache";
    private static final String RECORDINGS_DIR = "recordings";

    // User options
    private String videoName;
    private String protocol;
    private boolean useCache;
    private boolean recordEnabled;
    private boolean adaptiveEnabled;
    private boolean useSSL;
    private boolean useLoadBalancer;
    
    // Runtime state
    private double initialSpeed;
    private long startTime;
    private Process ffmpegProcess;  // ffmpeg process (cache or recording)
    private Process ffplayProcess;  // ffplay process (visible window)
    private int streamPort;
    private String sdpContent;      // SDP content for RTP streams (null for TCP/UDP)

    // Adaptive streaming fields
    private volatile boolean adaptiveSwitchRequested = false;   // flag to trigger quality switch - volatile: value is stored on memory instead of private caches
    private volatile String newVideoName = null;                // video after quality switch
    private String movieName;
    private int currentResolution;
    private String currentFormat;

    public VideoReceiver(String videoName, String protocol, boolean useCache, boolean recordEnabled, boolean adaptiveEnabled, boolean useSSL, boolean useLoadBalancer, double initialSpeed) {
        this.videoName = videoName;
        this.protocol = protocol;
        this.useCache = useCache;
        this.recordEnabled = recordEnabled;
        this.adaptiveEnabled = adaptiveEnabled;
        this.useSSL = useSSL;
        this.useLoadBalancer = useLoadBalancer;
        this.initialSpeed = initialSpeed;

        parseVideoName();

        // ensure cache and recordings folders exist
        new File(CACHE_DIR).mkdirs();
        new File(RECORDINGS_DIR).mkdirs();
        LOGGER.info("VideoReceiver initialized for: " + videoName);
    }

    @Override
    public void run() {
        // Keeps playing videos while adaptive streaming switches quality
        do {
            adaptiveSwitchRequested = false;  // reset flag before each playback
            playCurrentVideo();               // play the current video
        } while (adaptiveEnabled && adaptiveSwitchRequested && newVideoName != null); // Loop only if adaptive streaming is desired, a switch was requested, and a new video is available
    }

    private void playCurrentVideo() {
        LOGGER.info("Playing: " + videoName + " (" + protocol + ")");
        startTime = System.currentTimeMillis(); // playback duration tracking

        if (adaptiveEnabled) { // if adaptive streaming is enabled
            // start a background monitor that periodically checks internet speed and may trigger a quality switch
            Thread monitor = new Thread(new Runnable() {
                @Override
                public void run() { 
                    adaptiveMonitor(); 
                }
            });
            monitor.setDaemon(true); // JVM can exit when all the other threads are done running even if daemon thread hasnt finished - JVM kills it
            monitor.start();
        }

        try {
            //if video exists in cache, play it locally and skip streaming
            if (useCache) {
                File cached = new File(CACHE_DIR, videoName);
                if (cached.exists() && cached.length() > 10000) { // File must be larger than 10KB to be considered valid
                    LOGGER.info("Playing from cache: " + cached.getAbsolutePath());
                    playLocalFile(cached); // play directly - no network needed
                    sendStats();           // still report playback to server
                    return;                // exit early - skip streaming
                }
            }

            // stream request from server
            ServerConnection conn = new ServerConnection();
            conn.setUseLoadBalancer(useLoadBalancer);
            ServerConnection.StreamInfo info = conn.requestStream(videoName, protocol, useSSL);
            streamPort = info.port;     // port where server pushes the video
            sdpContent = info.sdp;      // SDP file content (only for RTP)
            LOGGER.info("Server streaming on port: " + streamPort);

            Thread.sleep(1000); // small delay to let server initialize the stream

            // Build the input URL for ffmpeg/ffplay
            String inputUrl = getStreamUrl();
            if (protocol.equals("RTP/UDP") && sdpContent != null && !sdpContent.isEmpty()) {  // RTP needs an SDP file
                Path tempSdp = Files.createTempFile("stream_", ".sdp");
                Files.write(tempSdp, sdpContent.getBytes());
                inputUrl = tempSdp.toString();
                LOGGER.info("Using SDP: " + inputUrl);
            }

        
            List<String> fileOutputs = new ArrayList<>();
            if (recordEnabled) { // recording saves only as much video as the player ran for
                String path = new File(RECORDINGS_DIR, videoName).getAbsolutePath().replace('\\', '/');
                fileOutputs.add("file:" + path);
                LOGGER.info("Recording to: " + path);
            }
            if (useCache) { // cache saves the complete video
                String path = new File(CACHE_DIR, videoName).getAbsolutePath().replace('\\', '/');
                fileOutputs.add("file:" + path);
                LOGGER.info("Caching to: " + path);
            }

            // ffmpeg and ffplay
            if (fileOutputs.isEmpty()) { // if there is no cache, then play directly with ffplay
                playDirectly(inputUrl);
            } else { // else use ffmpeg tee -> one input, multiple outputs (files + screen)
                streamAndRecord(inputUrl, fileOutputs);
            }

            // Wait for ffplay to finish - ffmpeg will keep running in background to finish cache download
            while (ffplayProcess != null && ffplayProcess.isAlive()) {
                if (adaptiveSwitchRequested) {
                    LOGGER.info("Aborting stream for adaptive switch.");
                    break;
                }
                Thread.sleep(500);
            }

            // Stop ffplay if still running
            if (ffplayProcess != null && ffplayProcess.isAlive()) { 
                ffplayProcess.destroy();
            }

            //  Handle ffmpeg lifecycle
            if (ffmpegProcess != null && ffmpegProcess.isAlive()) {
                if (useCache) { // Cache enabled - let ffmpeg finish downloading the full video to cache
                    LOGGER.info("Waiting for cache download to complete...");
                    ffmpegProcess.waitFor();
                    LOGGER.info("Cache download complete: " + videoName);
                } else {
                    ffmpegProcess.destroy();
                }
            }

        } catch (Exception e) {
            LOGGER.log(Level.SEVERE, "Playback error", e);
        } finally { 
            // Cleanup - stop player if still alive
            if (ffplayProcess != null && ffplayProcess.isAlive()) ffplayProcess.destroy(); 
            
            // On adaptive switch, abort everything (cache and recording will be incomplete)
            if (adaptiveSwitchRequested) { 
                if (ffmpegProcess != null && ffmpegProcess.isAlive()) ffmpegProcess.destroy();
            }

            sendStats(); // send playback statistics to server

            // If adaptive switch was requested, prepare the new video for next loop
            if (adaptiveSwitchRequested && newVideoName != null) {
                videoName = newVideoName;
                parseVideoName();
                LOGGER.info("Switching to: " + videoName);
            }
        }
    }
    
    // Play the stream directly with ffplay
    private void playDirectly(String url) throws Exception {
        String[] cmd = buildFFplayCommand(url);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true); // merge stderr with stdout for simpler logging
        ffplayProcess = pb.start();   // launch ffplay
        printProcessOutput(ffplayProcess.getInputStream(), "[FFplay] "); // Print ffplay output in a separate thread so it doesn't block
    }

    // Starts ffmpeg processes for cache/recording and pipes to ffplay
    private void streamAndRecord(String inputUrl, List<String> fileOutputs) throws Exception {

        // Build tee outputs - pipe:0/1/2 - stdin/stdout/stderr   
        StringBuilder teeOutputs = new StringBuilder(); // String that tells ffmpeg where to send the data
        teeOutputs.append("[f=mpegts]pipe:1");  
        for (String path : fileOutputs) {
            String cleanedPath = path.substring(5); // remove "file:" prefix
            String escapedPath = cleanedPath.replace(":", "\\:");
            teeOutputs.append("|[f=mpegts]").append(escapedPath);
        }
        
        LOGGER.info("Tee output: " + teeOutputs);

        List<String> cmdList = new ArrayList<>(Arrays.asList(
            "ffmpeg",
            "-probesize", "5000000",                    // analyze up to 5MB to detect stream format
            "-analyzeduration", "10000000",             // spend up to 10 seconds analyzing the stream
            "-fflags", "+genpts+discardcorrupt+igndts", // handle imperfect streams
            "-err_detect", "ignore_err"                 // skip minor errors
        ));

        // RTP needs protocol whitelist for security
        if (protocol.equals("RTP/UDP")) {
            cmdList.add("-protocol_whitelist");
            cmdList.add("file,udp,rtp");
        }

        cmdList.addAll(Arrays.asList(
            "-i", inputUrl,             // input
            "-map", "0",                // map all streams
            "-c", "copy",               // copy codec without reencoding
            "-f", "tee",                // tee muxer for multiple outputs
            teeOutputs.toString()
        ));

        ProcessBuilder pbFFmpeg = new ProcessBuilder(cmdList.toArray(new String[0]));
        LOGGER.info("FFmpeg: " + String.join(" ", cmdList));
        ffmpegProcess = pbFFmpeg.start();
        printProcessOutput(ffmpegProcess.getErrorStream(), "[FFmpeg] ");

        // Start ffplay reading from its stdin
        ProcessBuilder pbPlay = new ProcessBuilder("ffplay", "-i", "pipe:0", "-autoexit");
        pbPlay.redirectInput(ProcessBuilder.Redirect.PIPE);
        pbPlay.redirectErrorStream(true);
        ffplayProcess = pbPlay.start();
        printProcessOutput(ffplayProcess.getInputStream(), "[FFplay] ");

        // Pipes ffmpeg's stdout - ffplay's stdin
        Thread copier = new Thread(new Runnable() {
            @Override
            public void run() {
                try (InputStream in = ffmpegProcess.getInputStream();
                     OutputStream out = ffplayProcess.getOutputStream()) {
                    byte[] buf = new byte[8192];
                    int bytes;
                    while ((bytes = in.read(buf)) != -1) {
                        try {
                            out.write(buf, 0, bytes);
                            out.flush();
                        } catch (IOException writeEx) { // ffplay stdin closed (client closed player) 
                            LOGGER.info("FFplay closed; draining ffmpeg stdout for cache completion.");
                            drainSilently(in); // Drain the remaining stdout so ffmpeg keeps running and finishes writing the file outputs
                            return;
                        }
                    }
                } catch (IOException e) {
                    LOGGER.fine("Pipe copier finished: " + e.getMessage());
                }
            }
        });
        copier.setDaemon(true); // daemon thread dies automatically when the JVM exits
        copier.start();         // start copying data from ffmpeg pipe to ffplay player
    }

    // Reads and discards all remaining data from an InputStream
    private void drainSilently(InputStream in) {
        try {
            byte[] buf = new byte[8192];
            while (in.read(buf) != -1) { /* discard – keeps ffmpeg unblocked */ }
        } catch (IOException e) {
            // stream ended normally
        }
    }

    // ffplay command optimized for low-latency streaming
    private String[] buildFFplayCommand(String url) {
        List<String> cmd = new ArrayList<>(Arrays.asList(
            "ffplay",
            "-probesize", "5000000",        // scan up to 5MB to detect stream format
            "-analyzeduration", "5000000",  // spend up to 5 seconds analyzing the stream
            "-flags", "low_delay",          // minimize buffering for realtime playback
            "-framedrop",                   // drop frames if decoding is too slow
            "-sync", "ext",                 // sync to external clock
            "-autoexit"                     // close player when stream ends
        ));
        if (protocol.equals("RTP/UDP")) { // RTP requires whitelist to allow file, udp, and rtp protocols
            cmd.add("-protocol_whitelist");
            cmd.add("file,udp,rtp");
        }
        cmd.add("-i"); cmd.add(url); // input source (URL or SDP file path)
        return cmd.toArray(new String[0]);
    }

    // Play a locally stored video file from cache
    private void playLocalFile(File file) throws Exception {
        ProcessBuilder pb = new ProcessBuilder("ffplay", file.getAbsolutePath(), "-autoexit");
        pb.inheritIO(); // ffplay opens its own video window independently
        Process p = pb.start();
        p.waitFor();  // block until the user closes the player
    }

    // Input URL based on the streaming protocol
    private String getStreamUrl() {
        if (protocol.equals("TCP")) return "tcp://127.0.0.1:" + streamPort;     // TCP: client connects to server
        if (protocol.equals("RTP/UDP")) return "rtp://127.0.0.1:" + streamPort; // RTP: uses SDP file
        return "udp://127.0.0.1:" + streamPort;  // UDP: default
    }

    // Background thread that periodically checks internet speed and switches video quality if needed
    private void adaptiveMonitor() {
        while (!adaptiveSwitchRequested) {
            try {
                Thread.sleep(10000);  // check every 10 seconds
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            try {
                double newSpeed = SpeedTest.measure(); // Measure current download speed
                LOGGER.info(String.format("Adaptive: current speed %.2f Mbps (was %.2f)", newSpeed, initialSpeed));
                
                int targetRes = resolutionForSpeed(newSpeed); // Determine what resolution this speed can support
                
                // If resolution changed and is valid, find the matching video
                if (targetRes != currentResolution && targetRes > 0) {
                    String candidate = getVideoForResolution(targetRes);
                    if (candidate != null && !candidate.equals(videoName)) {
                        // Trigger a switch to the new video
                        newVideoName = candidate;
                        adaptiveSwitchRequested = true;
                        LOGGER.info("Adaptive switch to: " + newVideoName);
                        
                        // Kill current playback processes to start the switch
                        if (ffplayProcess != null) ffplayProcess.destroy();
                        if (ffmpegProcess != null) ffmpegProcess.destroy();
                        break;
                    }
                }
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Adaptive monitor error", e);
            }
        }
    }
    
    // Mapping internet speed to resolutions
    private int resolutionForSpeed(double speedMbps) {
        if (speedMbps >= 8.0) return 1080;
        if (speedMbps >= 5.0) return 720;
        if (speedMbps >= 2.5) return 480;
        if (speedMbps >= 1.0) return 360;
        if (speedMbps >= 0.5) return 240;
        return 0;
    }

    // Find a video with the given resolution from server's list
    private String getVideoForResolution(int targetRes) {
        try {
            ServerConnection conn = new ServerConnection();
            conn.setUseLoadBalancer(useLoadBalancer);
            List<String> videos = conn.requestVideos(100, currentFormat, useSSL); // Request ALL videos by passing a high speed (100 Mbps)
            String targetSuffix = "-" + targetRes + "p." + currentFormat;  // Build expected filename suffix (-resulution(p).format)
            for (String v : videos) { // Find video matching name and resolution
                if (v.startsWith(movieName) && v.endsWith(targetSuffix)) return v;
            }
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Cannot fetch video list for switch", e);
        }
        return null;
    }
    
    // Reads an InputStream in a separate thread and prints it to console
    private void printProcessOutput(InputStream stream, final String prefix) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        System.out.println(prefix + line);
                    }
                } catch (IOException e) {
                    LOGGER.fine(prefix + "stream closed");
                }
            }
        }).start();
    }

    // Send playback statistics to the server after a video finishes
    private void sendStats() {
        double duration = (System.currentTimeMillis() - startTime) / 1000; // Calculate how long the user watched (in seconds)
        int serverPort = useLoadBalancer ? 5000 : 5001;
        try (Socket socket = new Socket("localhost", serverPort);          // Open a connection to report the stats
            PrintWriter out = new PrintWriter(socket.getOutputStream(), true)) {
            out.println("STATS_END:" + videoName + ":" + duration);
            LOGGER.info("Sent stats: duration=" + duration + "s");
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Failed to send stats", e);
        }
    }
    
    // Parse filename to extract movie name, resolution, and format (Name-resolution(p).format)
    private void parseVideoName() {
        int lastDash = videoName.lastIndexOf("-");
        int dot = videoName.lastIndexOf(".");
        if (lastDash != -1 && dot != -1) {
            movieName = videoName.substring(0, lastDash);
            String resPart = videoName.substring(lastDash + 1, dot);
            try {
                currentResolution = Integer.parseInt(resPart.replace("p", ""));
            } catch (NumberFormatException e) {
                currentResolution = 0;
                LOGGER.warning("Cannot parse resolution from: " + videoName);
            }
            currentFormat = videoName.substring(dot + 1);
        } else { // bad filename
            movieName = videoName;
            currentResolution = 0;
            currentFormat = "";
        }
    }
}
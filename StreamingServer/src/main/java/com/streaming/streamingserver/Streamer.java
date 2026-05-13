package com.streaming.streamingserver;

import java.io.*;
import java.util.concurrent.TimeUnit;
import java.util.logging.*;

// Handles starting and stopping the streaming process for a given video file
public class Streamer {
    private static final Logger LOGGER = Logger.getLogger("Streamer");
    private String videoName;
    private Process currentProcess; // running ffmpeg process

    public Streamer(String videoName) {
        this.videoName = videoName;
    }

    // Starts streaming a video using the specified protocol and port
    // Stops any previously running stream first
    public void startStream(String protocol, int port) {
        stopStream(); // ensure no other stream is running

        try {
            File videoFile = new File("videos/" + videoName);
            if (!videoFile.exists()) {
                LOGGER.warning("Video not found: " + videoName);
                return;
            }

            System.out.println("Streaming " + videoName + " via " + protocol + " on port " + port);
            FFmpegWrapper wrapper = new FFmpegWrapper();
            currentProcess = wrapper.stream(videoFile.getAbsolutePath(), protocol, port);

            // Thread that reads FFmpeg's stderr
            Thread errorReader = new Thread(new Runnable() {
                @Override
                public void run() {
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(currentProcess.getErrorStream()))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            System.out.println("[FFmpeg] " + line);
                        }
                    } catch (Exception e) {
                        LOGGER.fine("FFmpeg error stream closed");
                    }
                }
            });
            errorReader.setDaemon(true);
            errorReader.start();

            // Thread that reads FFmpeg's stdout
            Thread outputReader = new Thread(new Runnable() {
                @Override
                public void run() {
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(currentProcess.getInputStream()))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            System.out.println("[FFmpeg] " + line);
                        }
                    } catch (Exception e) {
                        LOGGER.fine("FFmpeg output stream closed");
                    }
                }
            });
            outputReader.setDaemon(true);
            outputReader.start();

            // Give ffmpeg time to initialize and verify it started successfully
            Thread.sleep(3000);
            if (!currentProcess.isAlive()) {
                LOGGER.severe("FFmpeg process died with exit code: " + currentProcess.exitValue());
            } else {
                System.out.println("Stream started successfully");
            }
        } catch (Exception e) {
            LOGGER.log(Level.SEVERE, "Stream error", e);
        }
    }

    // Stops the current stream if it is still running
    public void stopStream() {
        if (currentProcess != null && currentProcess.isAlive()) {
            currentProcess.destroy(); // request termination
            try { 
                boolean finished = currentProcess.waitFor(2, TimeUnit.SECONDS); // Wait up to 2 seconds for the process to exit
                if(!finished) { // if still running - force kill process
                    currentProcess.destroyForcibly();  
                    LOGGER.fine("Stream did not stop in time, forced destroy");
                }
            } catch (InterruptedException e) {  // If interrupted - force kill the process
                currentProcess.destroyForcibly();
                Thread.currentThread().interrupt();
                LOGGER.fine("Stream stop interrupted, forced destroy");
            }
            currentProcess = null;
        }
    }
}
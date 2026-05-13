package com.streaming.streamingserver;

import java.io.*;
import java.time.*;
import java.time.format.*;
import java.util.logging.Level;
import java.util.logging.Logger;

// Logs video playback statistics to a file
public class StatisticsLogger {
    private static final String STATS_FILE = "statistics.log";
    private static final DateTimeFormatter dtf = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Logger LOGGER = Logger.getLogger("StatisticsLogger");

    // Log when a client starts watching a video
    public static void logStart(String clientIp, String video, String protocol, int resolution) {
        try (FileWriter fw = new FileWriter(STATS_FILE, true)) {
            String time = LocalDateTime.now().format(dtf);
            String line = String.format("[START] %s | IP: %s | Video: %s | Protocol: %s | Resolution: %dp%n", time, clientIp, video, protocol, resolution);
            fw.write(line);
            LOGGER.info("Statistics: " + line.trim());
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Error writing stats", e);
        }
    }

    // Log when a client finishes watching a video
    public static void logEnd(String clientIp, String video, double duration) {
        try (FileWriter fw = new FileWriter(STATS_FILE, true)) {
            String time = LocalDateTime.now().format(dtf);
            String line = String.format("[END] %s | IP: %s | Video: %s | Duration: %.2f seconds%n", time, clientIp, video, duration);
            fw.write(line);
            LOGGER.info("Statistics: " + line.trim());
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Error writing stats", e);
        }
    }
}
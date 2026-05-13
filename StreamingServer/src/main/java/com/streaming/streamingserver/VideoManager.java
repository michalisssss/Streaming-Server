package com.streaming.streamingserver;

import java.io.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

// Manages video library
public class VideoManager {
    private final String videoFolder = "videos";
    private final String[] formats = {"mp4", "mkv", "avi"};
    private final int[] resolutions = {240, 360, 480, 720, 1080};
    private final ArrayList<VideoFile> allVideos = new ArrayList<>();
    private final Object videoLock = new Object();   // lock provides thread safe access to the list
    private static final Logger logger = Logger.getLogger("VideoManager");

    // Check if a resolution can be played at given internet speed
    private boolean isResolutionSupported(double speedMbps, int resolution) {
        switch(resolution) {
            case 240: return speedMbps >= 0.5;
            case 360: return speedMbps >= 1.0;
            case 480: return speedMbps >= 2.5;
            case 720: return speedMbps >= 5.0;
            case 1080: return speedMbps >= 8.0;
            default: return false;
        }
    }

    // Generate all missing format/resolution combinations for each movie
    // Runs asynchronously so the server can accept clients immediately
    public void generateMissingVideos() {
        logger.info("Checking for missing videos...");

        File folder = new File(videoFolder);
        if (!folder.exists()) folder.mkdirs();

        File[] files = folder.listFiles();
        if (files == null) return;

        // Find the highest resolution source file for each movie
        Map<String, File> bestSourceForMovie = new HashMap<>();
        Map<String, Integer> bestResolutionForMovie = new HashMap<>();

        for (File f : files) {
            String name = f.getName();
            int lastDash = name.lastIndexOf("-");
            int dot = name.lastIndexOf(".");
            if (lastDash == -1 || dot == -1) continue; // skip files with unexpected naming

            String movieName = name.substring(0, lastDash);
            String resPart = name.substring(lastDash + 1, dot);
            int resolution = 0;
            try {
                resolution = Integer.parseInt(resPart.replace("p", "")); 
            } catch(NumberFormatException e) {
                logger.fine("Could not parse resolution from " + name);
            }
            
            // Keep the file with the highest resolution for each movie
            if (resolution > bestResolutionForMovie.getOrDefault(movieName, 0)) {
                bestResolutionForMovie.put(movieName, resolution);
                bestSourceForMovie.put(movieName, f);
            }
        }

        logger.info("Found movies: " + bestSourceForMovie.keySet());

        // Create missing format/resolution combinations using FFmpeg
        for (Map.Entry<String, File> entry : bestSourceForMovie.entrySet()) {
            String movie = entry.getKey();
            File bestFile = entry.getValue();
            int maxRes = bestResolutionForMovie.get(movie); // can't upscale higher

            for (String format : formats) {
                for (int res : resolutions) {
                    if (res > maxRes) continue;  // skip resolutions higher than the source
                    String targetName = movie + "-" + res + "p." + format;
                    File targetFile = new File(videoFolder, targetName);
                    if (!targetFile.exists()) {
                        logger.info("Creating: " + targetName);
                        try {
                            FFmpegWrapper wrapper = new FFmpegWrapper();
                            wrapper.convert(bestFile.getPath(), targetFile.getPath(), res);
                        } catch (Exception e) {
                            logger.log(Level.WARNING, "Failed to create " + targetName, e);
                        }
                    }
                }
            }
        }

        // Rescan the video folder to update the available videos list
        scanVideos();
        logger.info("Server ready with " + allVideos.size() + " videos");
    }

    //Scans the videos folder and builds the list of available video files
    public void scanVideos() {
        synchronized (videoLock) {
            allVideos.clear();
            File folder = new File(videoFolder);
            File[] files = folder.listFiles();
            if (files == null) return;

            for (File f : files) {
                if (f.isFile() && f.length() > 1000) { // skip files under 1KB (empty/corrupt)
                    String name = f.getName();
                    String format = getFormatFromName(name);
                    int resolution = getResolutionFromName(name);
                    if (resolution > 0 && format != null) {
                        allVideos.add(new VideoFile(name, resolution, format));
                    }
                }
            }
        }
        logger.info("Scanned " + allVideos.size() + " video files");
    }

    // Returns the total number of available videos.
    public int getTotalVideoCount() {
        synchronized (videoLock) {
            return allVideos.size();
        }
    }

    // Extract resolution from filename
    private int getResolutionFromName(String name) {
        if (name.contains("1080p")) return 1080;
        if (name.contains("720p")) return 720;
        if (name.contains("480p")) return 480;
        if (name.contains("360p")) return 360;
        if (name.contains("240p")) return 240;
        return 0;
    }

    // Extract format from filename
    private String getFormatFromName(String name) {
        int dotIndex = name.lastIndexOf(".");
        if (dotIndex > 0) return name.substring(dotIndex + 1);
        return null;
    }

    // Returns videos matching client's internet speed and desired format
    public List<VideoFile> getVideosForSpeed(double speed, String format) {
        ArrayList<VideoFile> result = new ArrayList<>();
        synchronized (videoLock) {
            for (VideoFile video : allVideos) {
                if (video.getFormat().equalsIgnoreCase(format) && isResolutionSupported(speed, video.getResolution())) {
                    result.add(video);
                }
            }
        }
        // Sort by resolution
        result.sort(new Comparator<VideoFile>() {
            @Override
            public int compare(VideoFile v1, VideoFile v2) {
                return Integer.compare(v1.getResolution(), v2.getResolution());
            }
        });
        logger.info("Returning " + result.size() + " videos for speed " + String.format("%.2f", speed) + " Mbps, format " + format);
        return result;
    }
}
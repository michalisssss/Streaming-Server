package com.streaming.streamingserver;

// Simple class to hold video file information
public class VideoFile {
    private String name;    
    private int resolution;  
    private String format;   

    public VideoFile(String name, int resolution, String format) {
        this.name = name;
        this.resolution = resolution;
        this.format = format;
    }

    public String getName() {
        return name;
    }

    public int getResolution() {
        return resolution;
    }

    public String getFormat() {
        return format;
    }

    @Override
    public String toString() {
        return name;
    }
}
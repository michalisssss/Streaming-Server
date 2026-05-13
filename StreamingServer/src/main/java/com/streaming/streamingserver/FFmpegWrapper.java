package com.streaming.streamingserver;

import java.io.*;
import java.util.logging.*;

// Wraps FFmpeg commands for video conversion and streaming
public class FFmpegWrapper {
    private static final Logger LOGGER = Logger.getLogger("FFmpegWrapper");

    // Converts a video file to a different resolution
    public void convert(String input, String output, int resolution) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(
            "ffmpeg", "-i", input,
            "-vf", "scale=-2:" + resolution, // scale height - auto-calculate width
            "-c:v", "libx264",               // video codec - H.264
            "-c:a", "aac",                   // audio codec - AAC
            "-b:a", "128k",                  // audio bitrate
            "-strict", "experimental",       // allow experimental codecs
            "-y", output                     // overwrite output file
        );
        pb.redirectErrorStream(true);  // merge stderr and stdout for output
        System.out.println("Converting: " + output);
        Process p = pb.start();

        // Read ffmpeg output in a separate thread to prevent buffer blocking
        Thread outputReader = new Thread(new Runnable() {
            @Override
            public void run() {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        System.out.println("[FFmpeg Convert] " + line);
                    }
                } catch (IOException e) {
                    LOGGER.fine("Conversion output reader finished");
                }
            }
        });
        outputReader.start();

        int exitCode = p.waitFor(); // wait for conversion to finish
        outputReader.join(5000);    // give reader thread time to print remaining output
        
        if (exitCode != 0) LOGGER.warning("FFmpeg exited with code " + exitCode + " for " + output);
        else System.out.println("Done: " + output);
    }

    // Starts FFmpeg to stream a video file using the selected protocol and port 
    public Process stream(String input, String protocol, int port) throws Exception {
        String[] cmd = buildCommand(input, protocol, port);
        System.out.println("FFmpeg command: " + String.join(" ", cmd));
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true); // merge stderr into stdout
        Process p = pb.start();
        return p;
    }

    // Constructs the correct FFmpeg command line based on the streaming protocol
    private String[] buildCommand(String input, String protocol, int port) {
        if (protocol.equals("TCP")) return buildTCPCommand(input, port);
        if (protocol.equals("RTP/UDP")) return buildRTPCommand(input, port);
        return buildUDPCommand(input, port);
    }

    // TCP - server listens and client connects
    private String[] buildTCPCommand(String input, int port) {
        return new String[]{
            "ffmpeg", 
            "-re",    // read input at native frame rate
            "-i", input,
            "-c:v", "copy",     // copy video without reencoding
            "-c:a", "aac",      // encode audio to AAC
            "-b:a", "128k",     // audio bitrate - 128 kbps
            "-f", "mpegts",     // streaming output format
            "tcp://127.0.0.1:" + port + "?listen" // wait for client to connect
        };
    }

    // UDP - client listens first and server sends to that port.
    private String[] buildUDPCommand(String input, int port) {
        return new String[]{
            "ffmpeg", 
            "-re",                     // read input at native frame rate
            "-i", input,
            "-c:v", "copy",            // copy video without reencoding
            "-c:a", "aac",             // encode audio to AAC
            "-b:a", "128k",            // audio bitrate: 128 kbps
            "-f", "mpegts",            // streaming output format
            "udp://127.0.0.1:" + port  // send packets to this address
        };
    }

    // RTP - video goes to port and audio goes to port+2
    private String[] buildRTPCommand(String input, int port) {
        int audioPort = port + 2; // audio on video port + 2
        String sdpFile = "videos/stream_" + port + ".sdp"; // SDP file so the client knows how to receive the streams

        return new String[]{
            "ffmpeg", 
            "-re",                              // read input at native frame rate
            "-i", input,
            "-an",                              // disable audio for video stream
            "-c:v", "libx264",                  // copy video without reencoding
            "-preset", "ultrafast",             // fastest encoding - minimal latency
            "-tune", "zerolatency",             // optimize for realtime streaming
            "-f", "rtp",                        // rtp output format
            "rtp://127.0.0.1:" + port,          // video RTP stream destination
            "-vn",                              // disable video for audio stream
            "-c:a", "aac",                      // audio codec - AAC
            "-b:a", "128k",                     // audio bitrate - 128 kbps
            "-strict", "experimental",          // allow experimental codecs
            "-f", "rtp",                            
            "rtp://127.0.0.1:" + audioPort,     // audio RTP stream destination
            "-sdp_file", sdpFile                // write SDP file for client
        };
    }
}
package com.streaming.streamingclient;

import java.io.*;
import java.net.*;
import java.util.*;
import javax.net.ssl.*;
import java.util.logging.*;

// Manages connections to the server
public class ServerConnection {
    private static final String HOST = "localhost";
    private static final int DIRECT_SERVER_PORT = 5001;
    private static final int LOAD_BALANCER_PORT = 5000;
    private static final Logger LOGGER = Logger.getLogger("ServerConnection");
    private boolean useLoadBalancer = false;

    public void setUseLoadBalancer(boolean use) { 
        this.useLoadBalancer = use; 
    }

    // Create a plain socket or SSL socket depending on the flag.
    private Socket createSocket(String host, int port, boolean useSSL) throws Exception {
        if (!useSSL) {
            return new Socket(host, port);
        } else {
            // Set truststore properties if not already set
            if (System.getProperty("javax.net.ssl.trustStore") == null) {
                System.setProperty("javax.net.ssl.trustStore", "server.keystore");
                System.setProperty("javax.net.ssl.trustStorePassword", "123456");
            }
            SSLSocketFactory sf = (SSLSocketFactory) SSLSocketFactory.getDefault();
            SSLSocket sslSocket = (SSLSocket) sf.createSocket(host, port);
            sslSocket.startHandshake();
            return sslSocket;
        }
    }

    // Request list of available videos for the given speed and format
    public List<String> requestVideos(double speed, String format, boolean useSSL) throws Exception {
        List<String> videos = new ArrayList<>();
        int port = useLoadBalancer ? LOAD_BALANCER_PORT : DIRECT_SERVER_PORT;
        LOGGER.info("Connecting to server on port " + port + " (SSL: " + useSSL + ")");
        
        // Create socket and send request
        try (Socket socket = createSocket(HOST, port, useSSL);
            PrintWriter out = new PrintWriter(socket.getOutputStream(), true);
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream()))) {
            
            // Send client's internet speed and desired video format
            out.println(speed);
            out.println(format);
            
            String line;
            while ((line = in.readLine()) != null && !line.equals("END")) {
                videos.add(line);
            }
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Failed to get video list", e);
            throw e;
        }
        LOGGER.info("Got " + videos.size() + " videos");
        return videos;
    }

    // Request a video stream – returns the port (and SDP file for RTP)
    public StreamInfo requestStream(String videoName, String protocol, boolean useSSL) throws Exception {
        int port = useLoadBalancer ? LOAD_BALANCER_PORT : DIRECT_SERVER_PORT;
        LOGGER.info("Requesting stream on port " + port + " (SSL: " + useSSL + ")");
        
        // Create socket and send request
        try (Socket socket = createSocket(HOST, port, useSSL);
            PrintWriter out = new PrintWriter(socket.getOutputStream(), true);
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream()))) {
            
            // Send video name and streaming protocol
            out.println(videoName);
            out.println(protocol);

            // parse server response
            String response = in.readLine();
            if (response != null && response.startsWith("STREAM_STARTING:")) {
                int streamPort = Integer.parseInt(response.substring("STREAM_STARTING:".length())); // port extraction
                String sdp = null;
                if (protocol.equals("RTP/UDP")) { // for RTP - read SDP file
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = in.readLine()) != null && !line.equals("END_SDP")) {
                        sb.append(line).append("\n"); // everything on a different line - makes SDP readable for ffplay
                    }
                    sdp = sb.toString();
                }
                LOGGER.info("Server will stream on port: " + streamPort);
                return new StreamInfo(streamPort, sdp);
            } else {
                throw new Exception("Server rejected: " + response);
            }
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Stream request failed", e);
            throw e;
        }
    }

    // stream information
    public static class StreamInfo {
        public int port;
        public String sdp;
        public StreamInfo(int port, String sdp) { 
            this.port = port; 
            this.sdp = sdp; 
        }
    }
}
package com.streaming.streamingserver;

import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.security.*;
import java.util.logging.*;

// Main class for server
public class StreamingServer {
    public static final int DEFAULT_PORT = 5001;
    private static final Logger logger = Logger.getLogger("StreamingServer");
    private static boolean useSSL = false;  // enable with -ssl argument
    private static int port = DEFAULT_PORT;

    public static void main(String[] args) {
        for (String arg : args) {
            if (arg.equals("-ssl")) {
                useSSL = true;
            } 
        }
        // setup logging file
        try {
            FileHandler fh = new FileHandler("server_" + port + ".log", true);
            fh.setFormatter(new SimpleFormatter());
            logger.addHandler(fh);
        } catch (Exception e) {
            System.out.println("Could not create log file");
        }

        startServer(); // initialize video library and start accepting clients
    }

    // Starts the streaming server, initializes the video library and waits for clients
    private static void startServer() {
        try {
            VideoManager manager = new VideoManager();
            // Generate missing videos in a background thread
            new Thread(new Runnable() {
                @Override
                public void run() {
                    logger.info("Starting video generation...");
                    manager.generateMissingVideos();
                    logger.info("Total videos: " + manager.getTotalVideoCount());
                }
            }).start();

            ServerSocket serverSocket;
            if (useSSL) { // Create SSL socket for encrypted connections (server.keystore required)
                SSLServerSocketFactory ssf = createSSLFactory();
                serverSocket = ssf.createServerSocket(port);
                logger.info("SSL Server ready on port " + port);
            } else { // Plain TCP socket  
                serverSocket = new ServerSocket(port);
                logger.info("Server ready on port " + port);
            }
            
            System.out.println("Streaming Server running on port " + port + (useSSL ? " (SSL enabled)" : ""));

            while (true) { // accept client connections and handle each in a new thread
                Socket client = serverSocket.accept(); // blocks until a client connects
                logger.info("Client connected: " + client.getInetAddress());
                new Thread(new ClientHandler(client, manager)).start(); // support multiple clients
            }
        } catch (Exception e) {
            logger.log(Level.SEVERE, "Server error", e);
            e.printStackTrace();
        }
    }

    // Creates an SSL socket factory using keystore
    private static SSLServerSocketFactory createSSLFactory() throws Exception {
        char[] pass = "123456".toCharArray(); // keystore password
        
        // Load keystore file (private key and certificate)
        KeyStore ks = KeyStore.getInstance("JKS"); // Java KeyStore format
        try (InputStream is = new FileInputStream("server.keystore")) {
            ks.load(is, pass);
        } catch (Exception e) {
            logger.log(Level.SEVERE, "Failed to load keystore", e);
            throw e;
        }
        
        // Create key manager - manager knows how to handle the authentication using the certificate
        KeyManagerFactory kmf = KeyManagerFactory.getInstance("SunX509");
        kmf.init(ks, pass);
        
        // Set up SSL/TLS with the key manager
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(kmf.getKeyManagers(), null, new SecureRandom());
        
        // Return factory that creates SSL server sockets (encrypted sockets)
        return context.getServerSocketFactory();
    }
}
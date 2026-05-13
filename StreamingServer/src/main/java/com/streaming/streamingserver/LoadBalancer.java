package com.streaming.streamingserver;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.*;

// Distributes client connections to backend servers
public class LoadBalancer {
    private List<BackendServer> backends;
    private int currentIndex = 0; // round-robin index
    private Logger logger = Logger.getLogger("LoadBalancer");
    private ExecutorService pool = Executors.newCachedThreadPool();  // thread pool for proxies and forwarders
    private VideoManager sharedVideoManager;    // shared across all backends

    public LoadBalancer() {
        // Setup logging to file
        try {
            FileHandler fh = new FileHandler("loadbalancer.log");
            fh.setFormatter(new SimpleFormatter()); // human readable logs instead of xml
            logger.addHandler(fh);
        } catch (Exception e) {
            System.err.println("Could not set up logging: " + e.getMessage());
        }

        // Shared video library
        sharedVideoManager = new VideoManager();

        // Register backend servers (same host, different ports)
        backends = new ArrayList<>();
        backends.add(new BackendServer("localhost", 5001));
        backends.add(new BackendServer("localhost", 5002));
        backends.add(new BackendServer("localhost", 5003));
        logger.info("Load Balancer initialized with " + backends.size() + " backends");
    }

    // Starts the load balancer and all its backend servers
    public void start() {
        logger.info("Starting Load Balancer on port 5000");

        // Start video generation in background (non-blocking)
        new Thread(new Runnable() {
            @Override
            public void run() {
                logger.info("Background video generation started...");
                try {
                    sharedVideoManager.generateMissingVideos();  // asynchronous generation
                } catch (Exception e) {
                    logger.log(Level.SEVERE, "Video generation failed", e);
                }
                logger.info("Background video generation finished. Total videos: " + sharedVideoManager.getTotalVideoCount());
            }
        }).start();

        // Launch each backend server in its own thread
        for (final BackendServer bs : backends) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    startBackendServer(bs.port, sharedVideoManager);
                }
            }).start();
            try { 
                Thread.sleep(2000); // backend server initialization delay
            } catch (InterruptedException e) {
                logger.warning("Backend startup delay interrupted");
                break;
            }
        }

        logger.info("All backend servers launched. Waiting for them to initialize...");
        
        // Time for backend servers to complete scanning for videos
        try {
            Thread.sleep(3000);
        } catch (InterruptedException e) {
            logger.warning("Initialization delay interrupted");
        }
        
        logger.info("Load Balancer ready to accept connections on port 5000");

        // Main accept loop
        try (ServerSocket balancerSocket = new ServerSocket(5000)) {
            logger.info("Load Balancer accepting connections on port 5000");
            while (true) {
                Socket clientSocket = balancerSocket.accept();
                BackendServer selected = getNextServer(); // round-robin selection
                logger.info("Routing client " + clientSocket.getInetAddress() + " -> " + selected);

                // Connect client to a backend server (TCP)
                Socket backendSocket = new Socket(selected.host, selected.port);
                selected.incrementConnections();

                // Proxy all control messages between client and backend
                ControlProxy proxy = new ControlProxy(clientSocket, backendSocket);
                pool.submit(proxy);
            }
        } catch (Exception e) {
            logger.log(Level.SEVERE, "Load Balancer fatal error", e);
        }
    }

    // Starts a single backend server (with its own ServerSocket and ClientHandler threads) on the given port
    private void startBackendServer(int port, VideoManager manager) {
        try (ServerSocket serverSocket = new ServerSocket(port)) {
            logger.info("Backend server started on port " + port);
            System.out.println("[Backend " + port + "] Listening for connections...");
            while (true) {
                Socket client = serverSocket.accept();
                System.out.println("[Backend " + port + "] New client connected: " + client.getInetAddress());
                new Thread(new ClientHandler(client, manager)).start();
            }
        } catch (Exception e) {
            logger.log(Level.SEVERE, "Backend " + port + " failed", e);
        }
    }

    // Round‑robin selection of the next backend server.
    private synchronized BackendServer getNextServer() {
        BackendServer server = backends.get(currentIndex);
        currentIndex = (currentIndex + 1) % backends.size();
        return server;
    }

    // A proxy that relays control messages between a client and a backend
    class ControlProxy implements Runnable {
        private Socket clientSocket;
        private Socket backendSocket;

        public ControlProxy(Socket clientSocket, Socket backendSocket) {
            this.clientSocket = clientSocket;
            this.backendSocket = backendSocket;
        }

        @Override
        public void run() {
            try (InputStream clientIn = clientSocket.getInputStream();
                 OutputStream clientOut = clientSocket.getOutputStream();
                 InputStream backendIn = backendSocket.getInputStream();
                 OutputStream backendOut = backendSocket.getOutputStream()) {

                logger.info("ControlProxy started: " + clientSocket.getInetAddress() + " <-> " + backendSocket.getPort());

                // Forward data from client to backend
                Thread clientToBackend = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            byte[] buffer = new byte[8192];
                            int bytes;
                            while ((bytes = clientIn.read(buffer)) != -1) {
                                backendOut.write(buffer, 0, bytes);
                                backendOut.flush();
                            }
                        } catch (IOException e) {
                            logger.fine("Client -> backend forwarding ended");
                        }
                    }
                });
                clientToBackend.start();

                // Read backend responses and forward to client
                BufferedReader backendReader = new BufferedReader(new InputStreamReader(backendIn));
                PrintWriter clientWriter = new PrintWriter(clientOut, true);
                String line;
                while ((line = backendReader.readLine()) != null) {
                    System.out.println("[LoadBalancer] Backend -> Client: " + line);
                    if (line.startsWith("STREAM_STARTING:")) { // Backend has started a stream and needs to be relayed
                        int backendPort = Integer.parseInt(line.substring("STREAM_STARTING:".length()));
                        System.out.println("[LoadBalancer] Intercepted stream request for backend port: " + backendPort);
                        
                        // Create a local listener for client's connection
                        ServerSocket lbListener = new ServerSocket(0);
                        int lbPort = lbListener.getLocalPort();
                        System.out.println("[LoadBalancer] Created media relay on port: " + lbPort);
                        
                        // Tell the client to connect to the local port instead of the backend's
                        clientWriter.println("STREAM_STARTING:" + lbPort);

                        // Forward any SDP lines from backend to client (for RTP)
                        String nextLine;
                        while ((nextLine = backendReader.readLine()) != null && !nextLine.equals("END_SDP")) {
                            clientWriter.println(nextLine);
                        }
                        if (nextLine != null) {
                            clientWriter.println("END_SDP");
                        }

                        // Start media forwarding between client and backend
                        final int finalBackendPort = backendPort;
                        pool.submit(new Runnable() {
                            @Override
                            public void run() {
                                streamForwarder(lbListener, backendSocket.getInetAddress().getHostAddress(), finalBackendPort);
                            }
                        });
                    } else {
                        clientWriter.println(line);  // pass through all other messages
                    }
                }
            } catch (IOException e) {
                logger.log(Level.WARNING, "ControlProxy error", e);
            } finally { // Cleanup connections
                try { 
                    clientSocket.close(); 
                } catch (IOException e) { 
                    logger.fine("Client socket close error"); 
                }
                try { 
                    backendSocket.close(); 
                } catch (IOException e) { 
                    logger.fine("Backend socket close error"); 
                }
                logger.info("ControlProxy finished for " + clientSocket.getInetAddress());
            }
        }

        // Accepts a client connection, connects to the backend stream port, and starts bidirectional forwarding
        private void streamForwarder(ServerSocket lbListener, String backendHost, int backendPort) {
            try {
                System.out.println("[LoadBalancer] Waiting for client media connection on port " + lbListener.getLocalPort());
                Socket client = lbListener.accept(); // wait for client to connect
                lbListener.close();                  // only one connection needed
                System.out.println("[LoadBalancer] Client media connection established, connecting to backend port " + backendPort);
                
                Socket backend = new Socket(backendHost, backendPort);
                System.out.println("[LoadBalancer] Starting bidirectional media relay");
                
                // Thread 1: client to backend  
                pool.submit(new Runnable() {
                    @Override
                    public void run() { 
                        forward(client, backend); 
                    }
                });
                // Thread 2: backend to client
                pool.submit(new Runnable() {
                    @Override
                    public void run() { 
                        forward(backend, client); 
                    }
                });
            } catch (Exception e) {
                logger.log(Level.WARNING, "Stream forwarding failed", e);
            }
        }

        // Forwards all bytes from one socket to another
        private void forward(Socket src, Socket dst) {
            try (InputStream in = src.getInputStream();
                 OutputStream out = dst.getOutputStream()) {
                byte[] buf = new byte[8192];
                int bytes;
                while ((bytes = in.read(buf)) != -1) {
                    out.write(buf, 0, bytes);
                    out.flush(); // sends whatever is stored in out immediately
                }
            } catch (Exception e) { // stream ended normally     
                logger.fine("Forwarding stream ended");
            } finally {
                try { 
                    src.close(); 
                } catch (IOException e) { 
                    logger.fine("From socket close error"); 
                }
                try { 
                    dst.close(); 
                } catch (IOException e) { 
                    logger.fine("To socket close error"); 
                }
            }
        }
    }

    // Simple backend server description
    static class BackendServer {
        String host;
        int port;
        int activeConnections; // client count

        BackendServer(String host, int port) {
            this.host = host;
            this.port = port;
            this.activeConnections = 0;
        }
        
        void incrementConnections() { 
            activeConnections++;  
        }
        
        @Override
        public String toString() {
            return host + ":" + port + " (conn: " + activeConnections + ")";
        }
    }

    // Entry point
    public static void main(String[] args) {
        System.out.println("Video Streaming Load Balancer");
        System.out.println("Initializing...");
        new LoadBalancer().start();
    }
}
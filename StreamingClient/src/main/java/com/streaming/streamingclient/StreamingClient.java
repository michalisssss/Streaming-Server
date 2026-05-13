package com.streaming.streamingclient;

import javax.swing.*;

// Main class for client application
public class StreamingClient {

    public static void main(String[] args) {
        // Start GUI in the Event Dispatch Thread
        SwingUtilities.invokeLater(new Runnable() {
            public void run() {
                new ClientGUI();
            }
        });
        System.out.println("Streaming Client started");
    }
}
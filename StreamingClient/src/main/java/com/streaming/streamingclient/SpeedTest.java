package com.streaming.streamingclient;

import fr.bmartel.speedtest.SpeedTestSocket;
import fr.bmartel.speedtest.SpeedTestReport;
import fr.bmartel.speedtest.inter.ISpeedTestListener;
import fr.bmartel.speedtest.model.SpeedTestError;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

// Measures internet download speed using a test file
public class SpeedTest {
    private static final int DURATION = 5000;  // 5 second test
    private static final String URL = "http://speedtest.tele2.net/10MB.zip";
    private static final double DEFAULT_SPEED = 2;
    private static final Logger LOGGER = Logger.getLogger("SpeedTest");

    // Run the speed test and return result in Mbps
    public static double measure() {
        final SpeedTestSocket speedTestSocket = new SpeedTestSocket();
        final CountDownLatch latch = new CountDownLatch(1);
        final double[] result = {DEFAULT_SPEED};  // array contents can change even if its a final reference

        LOGGER.info("Starting speed test...");

        // Listen for test completion
        speedTestSocket.addSpeedTestListener(new ISpeedTestListener() {
            @Override
            public void onCompletion(SpeedTestReport report) {       
                double speedMbps = report.getTransferRateBit().doubleValue() / 1000000; // Convert bps to Mbps
                result[0] = speedMbps; // change value inside the array
                LOGGER.info("Speed measured: " + String.format("%.2f", speedMbps) + " Mbps");
                latch.countDown();
            }

            @Override
            public void onError(SpeedTestError error, String errorMessage) {
                LOGGER.warning("Speed test error: " + errorMessage);
                latch.countDown();  // Use default speed
            }

            @Override
            public void onProgress(float percent, SpeedTestReport report) {}
        });

        // Start the download test
        speedTestSocket.startFixedDownload(URL, DURATION);

        try {
            // Wait up to 10 seconds for test to complete (10 instead of 5 - extra 5 seconds safety margin)
            if (!latch.await(10, TimeUnit.SECONDS)) {
                LOGGER.warning("Speed test timed out");
                return DEFAULT_SPEED;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOGGER.warning("Speed test interrupted, using default speed");
            return DEFAULT_SPEED;
        }

        return result[0];
    }
}
package com.example.wishieldrogueaccesspointdetectorapp.service;

import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import androidx.core.app.NotificationCompat;

import com.example.wishieldrogueaccesspointdetectorapp.R;
import com.example.wishieldrogueaccesspointdetectorapp.detect.SecurityNotificationHelper;

import java.io.FileInputStream;
import java.io.IOException;

public class RogueVpnService extends VpnService implements Runnable {

    private static final String TAG = "RogueVpnService";

    public static final String ACTION_START_BLOCK = "com.example.wishield.START_BLOCK";
    public static final String ACTION_STOP_BLOCK = "com.example.wishield.STOP_BLOCK";
    public static final String EXTRA_NETWORK_NAME = "extra_network_name";

    private static boolean isRunning = false;

    private Thread vpnThread;
    private ParcelFileDescriptor vpnInterface;

    public static boolean isRunning() {
        return isRunning;
    }

    public static void startBlocking(Context context, String networkName) {
        Intent intent = new Intent(context, RogueVpnService.class);
        intent.setAction(ACTION_START_BLOCK);
        intent.putExtra(EXTRA_NETWORK_NAME, networkName);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    public static void stopBlocking(Context context) {
        Intent intent = new Intent(context, RogueVpnService.class);
        intent.setAction(ACTION_STOP_BLOCK);
        context.startService(intent);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP_BLOCK.equals(intent.getAction())) {
            stopVpn();
            return START_NOT_STICKY;
        }

        String networkName = intent != null && intent.hasExtra(EXTRA_NETWORK_NAME)
                ? intent.getStringExtra(EXTRA_NETWORK_NAME)
                : "Unsafe Network";
        startForegroundNotification(networkName);
        startVpn();
        return START_STICKY;
    }

    private void startForegroundNotification(String networkName) {
        SecurityNotificationHelper.createNotificationChannel(this);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, SecurityNotificationHelper.CHANNEL_ID)
                .setSmallIcon(R.drawable.wishiled_icon)
                .setContentTitle("🛡️ WiShield Protection Active")
                .setContentText("All internet traffic on \"" + networkName + "\" is currently BLOCKED.")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setOngoing(true);

        startForeground(1002, builder.build());
    }

    private synchronized void startVpn() {
        if (isRunning) {
            return;
        }

        try {
            Builder builder = new Builder();
            builder.setSession("WiShield Traffic Sinkhole");
            builder.addAddress("10.1.0.1", 32);
            builder.addRoute("0.0.0.0", 0);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                builder.setMetered(false);
            }

            vpnInterface = builder.establish();
            if (vpnInterface != null) {
                isRunning = true;
                vpnThread = new Thread(this, "RogueVpnThread");
                vpnThread.start();
                Log.i(TAG, "VpnService Sinkhole established successfully.");
            }
        } catch (Exception e) {
            Log.e(TAG, "Error starting VpnService: " + e.getMessage(), e);
            stopVpn();
        }
    }

    @Override
    public void run() {
        // Read packets from the TUN interface and drop them immediately (Sinkhole)
        try (FileInputStream in = new FileInputStream(vpnInterface.getFileDescriptor())) {
            byte[] buffer = new byte[32768];
            while (isRunning && !Thread.currentThread().isInterrupted()) {
                int read = in.read(buffer);
                if (read <= 0) {
                    break;
                }
                // Intentionally do NOT forward packets anywhere (blackhole / sinkhole)
            }
        } catch (IOException e) {
            Log.d(TAG, "VPN interface closed: " + e.getMessage());
        } finally {
            stopVpn();
        }
    }

    private synchronized void stopVpn() {
        isRunning = false;

        if (vpnThread != null) {
            vpnThread.interrupt();
            vpnThread = null;
        }

        if (vpnInterface != null) {
            try {
                vpnInterface.close();
            } catch (IOException ignored) {
            }
            vpnInterface = null;
        }

        stopForeground(true);
        stopSelf();
        Log.i(TAG, "VpnService Sinkhole stopped.");
    }

    @Override
    public void onDestroy() {
        stopVpn();
        super.onDestroy();
    }
}

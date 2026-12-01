package com.example.wishieldrogueaccesspointdetectorapp;

import android.content.Intent;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.wishieldrogueaccesspointdetectorapp.detect.RogueDetector;
import com.example.wishieldrogueaccesspointdetectorapp.detect.SecurityNotificationHelper;
import com.example.wishieldrogueaccesspointdetectorapp.model.AccessPoint;
import com.example.wishieldrogueaccesspointdetectorapp.model.Verdict;
import com.example.wishieldrogueaccesspointdetectorapp.scan.ScanRepository;
import com.example.wishieldrogueaccesspointdetectorapp.scan.WifiScanner;
import com.example.wishieldrogueaccesspointdetectorapp.service.RogueVpnService;
import com.example.wishieldrogueaccesspointdetectorapp.ui.NetworkAdapter;
import com.google.android.material.button.MaterialButton;

import java.util.ArrayList;
import java.util.List;

public class DashboardActivity extends AppCompatActivity
        implements WifiScanner.Listener, NetworkAdapter.OnCardActionListener {

    private static final int PERMISSION_REQUEST = 2001;
    private static final int VPN_REQUEST_CODE = 3001;

    private enum Filter { ALL, SAFE, FLAGGED }

    private WifiScanner scanner;
    private NetworkAdapter adapter;
    private Filter activeFilter = Filter.ALL;
    private boolean initialScanPending = true;

    private List<AccessPoint> allResults = new ArrayList<>();
    private AccessPoint currentlyAlertedAp = null;
    private AccessPoint pendingVpnAp = null;

    private TextView statTotal, statSafe, statFlagged;
    private TextView tabAll, tabSafe, tabFlagged;
    private TextView emptyState;
    private RecyclerView recyclerView;
    private MaterialButton btnRescan;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_dashboard);

        statTotal = findViewById(R.id.statTotal);
        statSafe = findViewById(R.id.statSafe);
        statFlagged = findViewById(R.id.statFlagged);

        tabAll = findViewById(R.id.tabAll);
        tabSafe = findViewById(R.id.tabSafe);
        tabFlagged = findViewById(R.id.tabFlagged);

        emptyState = findViewById(R.id.emptyState);
        recyclerView = findViewById(R.id.networkList);
        btnRescan = findViewById(R.id.btnRescan);

        adapter = new NetworkAdapter(this);
        recyclerView.setLayoutManager(new LinearLayoutManager(this));
        recyclerView.setAdapter(adapter);

        scanner = new WifiScanner(this, this);

        btnRescan.setOnClickListener(v -> startScan());
        tabAll.setOnClickListener(v -> applyFilter(Filter.ALL));
        tabSafe.setOnClickListener(v -> applyFilter(Filter.SAFE));
        tabFlagged.setOnClickListener(v -> applyFilter(Filter.FLAGGED));

        // MainActivity already scanned before navigating here, so show those
        // results immediately rather than making the user wait again.
        allResults = ScanRepository.getInstance().getResults();
        render();
    }

    @Override
    protected void onStart() {
        super.onStart();
        try {
            if (scanner != null) {
                scanner.start();
            }
        } catch (Exception e) {
            android.util.Log.e("DashboardActivity", "Error starting scanner: " + e.getMessage());
        }

        // The initial scan has to happen after scanner.start() has registered
        // the broadcast receiver — kicking it off in onCreate would race the
        // registration and the results could arrive with nothing listening.
        if (initialScanPending) {
            initialScanPending = false;
            if (allResults.isEmpty()) {
                // Empty means the process was restarted or the user landed here
                // directly, so there is nothing cached to show.
                startScan();
            }
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        try {
            if (scanner != null) {
                scanner.stop();
            }
        } catch (Exception e) {
            android.util.Log.e("DashboardActivity", "Error stopping scanner: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // Scanning
    // ------------------------------------------------------------------

    private void startScan() {
        if (!WifiScanner.hasPermissions(this)) {
            ActivityCompat.requestPermissions(this, WifiScanner.requiredPermissions(),
                    PERMISSION_REQUEST);
            return;
        }

        LocationManager locationManager = (LocationManager) getSystemService(LOCATION_SERVICE);
        boolean isLocationEnabled = false;
        if (locationManager != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                isLocationEnabled = locationManager.isLocationEnabled();
            } else {
                isLocationEnabled = locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                        locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
            }
        }

        if (!isLocationEnabled) {
            Toast.makeText(this, "Please enable Location/GPS to scan Wi-Fi networks.", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
            return;
        }

        btnRescan.setEnabled(false);
        btnRescan.setText(R.string.scanning);
        scanner.requestScan();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                            @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PERMISSION_REQUEST) {
            if (WifiScanner.hasPermissions(this)) {
                startScan();
            } else {
                Toast.makeText(this, R.string.permission_needed, Toast.LENGTH_LONG).show();
                render();
            }
        }
    }

    @Override
    public void onScanComplete(List<AccessPoint> accessPoints) {
        runOnUiThread(() -> {
            allResults = accessPoints;
            resetRescanButton();
            render();
        });
    }

    @Override
    public void onScanFailed(String message) {
        runOnUiThread(() -> {
            resetRescanButton();
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            render();
        });
    }

    private void resetRescanButton() {
        btnRescan.setEnabled(true);
        btnRescan.setText(R.string.rescan_network);
    }

    // ------------------------------------------------------------------
    // Rendering
    // ------------------------------------------------------------------

    private void applyFilter(Filter filter) {
        activeFilter = filter;
        render();
    }

    private void render() {
        RogueDetector.Summary summary = RogueDetector.summarise(allResults);
        statTotal.setText(String.valueOf(summary.total));
        statSafe.setText(String.valueOf(summary.safe));
        statFlagged.setText(String.valueOf(summary.flagged));

        styleTab(tabAll, activeFilter == Filter.ALL);
        styleTab(tabSafe, activeFilter == Filter.SAFE);
        styleTab(tabFlagged, activeFilter == Filter.FLAGGED);

        List<AccessPoint> visible = new ArrayList<>();
        for (AccessPoint ap : allResults) {
            boolean flagged = ap.verdict != Verdict.SAFE;
            if (activeFilter == Filter.ALL
                    || (activeFilter == Filter.SAFE && !flagged)
                    || (activeFilter == Filter.FLAGGED && flagged)) {
                visible.add(ap);
            }
        }
        adapter.submit(visible);

        boolean nothingToShow = visible.isEmpty();
        emptyState.setVisibility(nothingToShow ? View.VISIBLE : View.GONE);
        recyclerView.setVisibility(nothingToShow ? View.GONE : View.VISIBLE);

        if (nothingToShow) {
            emptyState.setText(allResults.isEmpty()
                    ? getString(R.string.empty_no_scan)
                    : getString(R.string.empty_no_match));
        }

        checkConnectedNetworkAlerts();
    }

    private void checkConnectedNetworkAlerts() {
        AccessPoint connectedAp = getConnectedAccessPoint();
        if (connectedAp != null && connectedAp.verdict != Verdict.SAFE) {
            SecurityNotificationHelper.sendUnsafeWifiNotification(this, connectedAp);

            if (currentlyAlertedAp == null || !currentlyAlertedAp.bssid.equalsIgnoreCase(connectedAp.bssid)) {
                currentlyAlertedAp = connectedAp;
                showUnsafeConnectionDialog(connectedAp);
            }
        }
    }

    private AccessPoint getConnectedAccessPoint() {
        android.net.wifi.WifiManager wifiManager = (android.net.wifi.WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        if (wifiManager == null || !wifiManager.isWifiEnabled()) {
            return null;
        }
        android.net.wifi.WifiInfo info = wifiManager.getConnectionInfo();
        if (info == null || info.getBSSID() == null || "<unknown bssid>".equalsIgnoreCase(info.getBSSID())) {
            return null;
        }
        String connectedBssid = info.getBSSID().toLowerCase();

        for (AccessPoint ap : allResults) {
            if (ap.bssid != null && ap.bssid.equalsIgnoreCase(connectedBssid)) {
                return ap;
            }
        }
        return null;
    }

    private void showUnsafeConnectionDialog(AccessPoint ap) {
        View dialogView = getLayoutInflater().inflate(R.layout.dialog_security_block, null);

        ImageView iconView = dialogView.findViewById(R.id.ivDialogIcon);
        TextView titleView = dialogView.findViewById(R.id.tvDialogTitle);
        TextView detailsView = dialogView.findViewById(R.id.tvThreatDetails);
        MaterialButton btnBlockTraffic = dialogView.findViewById(R.id.btnBlockTraffic);
        MaterialButton btnAction = dialogView.findViewById(R.id.btnKeepBlocked);
        TextView btnDismiss = dialogView.findViewById(R.id.tvOverrideConnect);

        boolean isRogue = ap.verdict == Verdict.ROGUE;
        int accentColor = ContextCompat.getColor(this, isRogue ? R.color.status_red : R.color.status_yellow);

        titleView.setText(R.string.unsafe_wifi_alert_title);
        titleView.setTextColor(accentColor);

        if (iconView != null) {
            iconView.setImageResource(R.drawable.transparent_2);
            iconView.setImageTintList(android.content.res.ColorStateList.valueOf(accentColor));
            iconView.setBackgroundColor(isRogue ? 0x26EF4444 : 0x26F59E0B);
        }

        StringBuilder details = new StringBuilder();
        details.append("You are currently connected to \"").append(ap.getDisplaySsid()).append("\".\n\n");
        details.append("Security Status: ").append(ap.getSecurityLabel()).append(" (").append(ap.verdict.name()).append(")\n\n");
        if (ap.reasons != null && !ap.reasons.isEmpty()) {
            details.append("Threat Findings:\n");
            for (String reason : ap.reasons) {
                details.append("• ").append(reason).append("\n");
            }
        } else {
            details.append("This network is unencrypted or suspicious.");
        }

        detailsView.setText(details.toString());

        if (RogueVpnService.isRunning()) {
            btnBlockTraffic.setText(R.string.btn_disable_shield);
            btnBlockTraffic.setBackgroundTintList(android.content.res.ColorStateList.valueOf(ContextCompat.getColor(this, R.color.button_color)));
            btnBlockTraffic.setOnClickListener(v -> deactivateVpnBlock());
        } else {
            btnBlockTraffic.setText(R.string.btn_enable_shield);
            btnBlockTraffic.setBackgroundTintList(android.content.res.ColorStateList.valueOf(ContextCompat.getColor(this, R.color.status_red)));
            btnBlockTraffic.setOnClickListener(v -> requestVpnBlock(ap));
        }

        btnAction.setText(R.string.btn_disconnect_settings);
        btnAction.setBackgroundTintList(android.content.res.ColorStateList.valueOf(ContextCompat.getColor(this, R.color.primary_blue)));
        btnAction.setOnClickListener(v -> onConnect(ap));

        btnDismiss.setText(R.string.dialog_dismiss);

        androidx.appcompat.app.AlertDialog dialog = new androidx.appcompat.app.AlertDialog.Builder(this)
                .setView(dialogView)
                .create();

        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        }

        btnDismiss.setOnClickListener(v -> dialog.dismiss());
        dialog.show();
    }

    @SuppressWarnings("deprecation")
    private void requestVpnBlock(AccessPoint ap) {
        pendingVpnAp = ap;
        Intent vpnPrepareIntent = android.net.VpnService.prepare(this);
        if (vpnPrepareIntent != null) {
            startActivityForResult(vpnPrepareIntent, VPN_REQUEST_CODE);
        } else {
            activateVpnBlock(ap);
        }
    }

    private void activateVpnBlock(AccessPoint ap) {
        String networkName = ap != null ? ap.getDisplaySsid() : "Unsafe Network";
        RogueVpnService.startBlocking(this, networkName);
        Toast.makeText(this, R.string.shield_active_toast, Toast.LENGTH_LONG).show();
    }

    private void deactivateVpnBlock() {
        RogueVpnService.stopBlocking(this);
        Toast.makeText(this, R.string.shield_inactive_toast, Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == VPN_REQUEST_CODE) {
            if (resultCode == RESULT_OK) {
                activateVpnBlock(pendingVpnAp);
            } else {
                Toast.makeText(this, "VPN permission is required to block network traffic.", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void styleTab(TextView tab, boolean selected) {
        tab.setBackgroundResource(selected
                ? R.drawable.rescan_button_background
                : R.drawable.filter_tab_background);
        tab.setTextColor(ContextCompat.getColor(this,
                selected ? R.color.white_text : R.color.secondary_white));
    }

    // ------------------------------------------------------------------
    // Card actions
    // ------------------------------------------------------------------

    @Override
    public void onShowReasons(AccessPoint ap) {
        View dialogView = getLayoutInflater().inflate(R.layout.dialog_network_reasons, null);

        TextView titleView = dialogView.findViewById(R.id.dialogTitle);
        TextView badgeView = dialogView.findViewById(R.id.dialogBadge);
        TextView bssidVendorView = dialogView.findViewById(R.id.dialogBssidVendor);
        TextView securityView = dialogView.findViewById(R.id.dialogSecurity);
        TextView bandView = dialogView.findViewById(R.id.dialogBand);
        TextView signalView = dialogView.findViewById(R.id.dialogSignal);
        TextView reasonsView = dialogView.findViewById(R.id.dialogReasons);
        android.widget.ImageView iconView = dialogView.findViewById(R.id.dialogIcon);
        MaterialButton closeBtn = dialogView.findViewById(R.id.dialogCloseButton);

        titleView.setText(ap.getDisplaySsid());
        bssidVendorView.setText(getString(R.string.bssid_vendor_format, ap.bssid, ap.vendor));
        securityView.setText(ap.getSecurityLabel());
        bandView.setText(ap.getBand());
        signalView.setText(getString(R.string.signal_dbm, ap.level));

        int accent;
        int badgeBackground;
        String badgeText;

        switch (ap.verdict) {
            case ROGUE:
                accent = ContextCompat.getColor(this, R.color.status_red);
                badgeBackground = R.drawable.badge_revoked_background;
                badgeText = getString(R.string.revoke_access);
                break;
            case SUSPICIOUS:
                accent = ContextCompat.getColor(this, R.color.status_yellow);
                badgeBackground = R.drawable.badge_warning_background;
                badgeText = getString(R.string.badge_suspicious);
                break;
            default:
                accent = ContextCompat.getColor(this, R.color.status_green);
                badgeBackground = R.drawable.badge_safe_background;
                badgeText = getString(R.string.badge_safe);
        }

        badgeView.setText(badgeText);
        badgeView.setTextColor(accent);
        badgeView.setBackgroundResource(badgeBackground);
        iconView.setImageTintList(android.content.res.ColorStateList.valueOf(accent));

        StringBuilder body = new StringBuilder();
        if (ap.reasons.isEmpty()) {
            body.append(getString(R.string.no_findings));
        } else {
            for (int i = 0; i < ap.reasons.size(); i++) {
                if (i > 0) {
                    body.append("\n\n");
                }
                body.append("• ").append(ap.reasons.get(i));
            }
        }
        reasonsView.setText(body.toString());

        androidx.appcompat.app.AlertDialog dialog = new androidx.appcompat.app.AlertDialog.Builder(this)
                .setView(dialogView)
                .create();

        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        }

        closeBtn.setOnClickListener(v -> dialog.dismiss());

        dialog.show();
    }

    @Override
    public void onConnect(AccessPoint ap) {
        // Android no longer lets an app silently join an arbitrary network, so
        // the honest thing is to hand the user to the system Wi-Fi picker.
        try {
            Intent intent = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    ? new Intent(Settings.Panel.ACTION_WIFI)
                    : new Intent(Settings.ACTION_WIFI_SETTINGS);
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, R.string.cannot_open_wifi_settings, Toast.LENGTH_SHORT).show();
        }
    }
}

package uk.matthew.scalemate;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.google.android.material.materialswitch.MaterialSwitch;

import java.util.ArrayList;
import java.util.List;

/** Scan screen: finds nearby Renpho scales, remembers yours and opens the weigh screen. */
public class MainActivity extends AppCompatActivity implements ScaleScanner.Listener {

    private ScaleScanner scanner;
    private final List<ScaleScanner.Hit> hits = new ArrayList<>();
    private DeviceAdapter adapter;
    private TextView status;
    private MaterialSwitch showAll;
    private boolean autoOpenedSaved;
    private boolean remembered;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        setSupportActionBar(findViewById(R.id.toolbar));
        status = findViewById(R.id.status);
        RecyclerView rv = findViewById(R.id.devices);
        rv.setLayoutManager(new LinearLayoutManager(this));
        adapter = new DeviceAdapter();
        rv.setAdapter(adapter);

        MaterialButton history = findViewById(R.id.historyBtn);
        history.setOnClickListener(v ->
                startActivity(new Intent(this, HistoryActivity.class)));
        MaterialButton settings = findViewById(R.id.settingsBtn);
        settings.setOnClickListener(v ->
                startActivity(new Intent(this, SettingsActivity.class)));

        ExtendedFloatingActionButton scan = findViewById(R.id.scanBtn);
        scan.setOnClickListener(v -> startScanSafely());

        showAll = findViewById(R.id.showAll);
        showAll.setOnCheckedChangeListener((b, checked) -> {
            if (scanner != null) {
                scanner.setMatchAll(checked);
                startScanSafely();
            }
        });

        scanner = new ScaleScanner(this, this);
        requestPermsThenScan();
    }

    private void requestPermsThenScan() {
        List<String> needed = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)
                    != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.BLUETOOTH_SCAN);
            }
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                    != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.BLUETOOTH_CONNECT);
            }
        } else {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                    != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.ACCESS_FINE_LOCATION);
            }
        }
        if (!needed.isEmpty()) {
            ActivityCompat.requestPermissions(this,
                    needed.toArray(new String[0]), 1);
        } else {
            nextAfterPerms();
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, @NonNull String[] perms,
            @NonNull int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        boolean ok = true;
        for (int r : results) if (r != PackageManager.PERMISSION_GRANTED) ok = false;
        if (ok) {
            nextAfterPerms();
        } else {
            status.setText("Bluetooth permissions are needed to find the scale");
        }
    }

    /** Permissions granted: go straight to the saved scale, or scan for one. */
    private void nextAfterPerms() {
        if (autoOpenedSaved) return;
        autoOpenedSaved = true;
        SharedPreferences p = getSharedPreferences("scalemate_device", MODE_PRIVATE);
        String addr = p.getString("address", null);
        if (addr != null) {
            status.setText("Connecting to saved scale...");
            openMeasure(addr, p.getString("name", "Saved scale"),
                    p.getBoolean("x55aaExtended", false));
            return;
        }
        startScanSafely();
    }

    private void startScanSafely() {
        hits.clear();
        adapter.notifyDataSetChanged();
        try {
            scanner.setMatchAll(showAll != null && showAll.isChecked());
            scanner.startScan();
            status.setText("Scanning... step on the scale to wake it up");
        } catch (Exception e) {
            status.setText("Scan failed: " + e.getMessage());
        }
    }

    /** Remember an identified scale and open the weigh screen for it. */
    private void rememberAndConnect(ScaleScanner.Hit hit) {
        SharedPreferences p = getSharedPreferences("scalemate_device", MODE_PRIVATE);
        p.edit()
                .putString("address", hit.device.getAddress())
                .putString("name", hit.name)
                .putBoolean("x55aaExtended", hit.x55aaExtended)
                .putBoolean("identified", true)
                .apply();
    }

    private void openMeasure(String address, String name, boolean x55aaExtended) {
        try {
            BluetoothAdapter ba = ((BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE))
                    .getAdapter();
            ba.getRemoteDevice(address);
        } catch (Exception e) {
            status.setText("Couldn't reach the saved scale address");
            getSharedPreferences("scalemate_device", MODE_PRIVATE).edit().clear().apply();
            startScanSafely();
            return;
        }
        scanner.stopScan();
        Intent i = new Intent(this, MeasureActivity.class);
        i.putExtra("address", address);
        i.putExtra("name", name);
        i.putExtra("x55aaExtended", x55aaExtended);
        startActivity(i);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (scanner != null && autoOpenedSaved && !scanner.isScanning()) {
            startScanSafely();
        }
    }

    @Override
    protected void onDestroy() {
        if (scanner != null) scanner.stopScan();
        super.onDestroy();
    }

    @Override
    public void onCleared() {
        hits.clear();
        runOnUiThread(() -> adapter.notifyDataSetChanged());
    }

    @Override
    public void onHit(ScaleScanner.Hit hit) {
        runOnUiThread(() -> {
            for (ScaleScanner.Hit h : hits) {
                if (h.device.getAddress().equals(hit.device.getAddress())) {
                    h.rssi = hit.rssi;
                    adapter.notifyItemChanged(hits.indexOf(h));
                    return;
                }
            }
            hits.add(hit);
            adapter.notifyItemInserted(hits.size() - 1);
            if (!"not identified".equals(hit.kind) && !remembered) {
                remembered = true;
                rememberAndConnect(hit);
                status.setText("Found " + hit.name + ", connecting...");
                openMeasure(hit.device.getAddress(), hit.name, hit.x55aaExtended);
            }
        });
    }

    @Override
    public void onError(String message) {
        runOnUiThread(() -> status.setText(message));
    }

    private class DeviceAdapter extends RecyclerView.Adapter<VH> {
        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_device, parent, false);
            return new VH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int pos) {
            ScaleScanner.Hit hit = hits.get(pos);
            h.name.setText(hit.name);
            h.sub.setText(hit.device.getAddress() + "  ·  " + hit.rssi + " dBm"
                    + "  ·  " + hit.kind
                    + (hit.x55aaExtended ? "  ·  extended" : ""));
            h.itemView.setOnClickListener(v -> {
                remembered = true;
                rememberAndConnect(hit);
                openMeasure(hit.device.getAddress(), hit.name, hit.x55aaExtended);
            });
        }

        @Override
        public int getItemCount() {
            return hits.size();
        }
    }

    private static class VH extends RecyclerView.ViewHolder {
        final TextView name;
        final TextView sub;

        VH(View v) {
            super(v);
            name = v.findViewById(R.id.name);
            sub = v.findViewById(R.id.sub);
        }
    }
}

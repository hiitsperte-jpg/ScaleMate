package uk.matthew.scalemate;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.MenuItem;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** Live weigh-in screen. */
public class MeasureActivity extends AppCompatActivity implements ScaleSession.Listener {

    private ScaleSession session;
    private ReadingsDb db;
    private ScaleProfile profile;
    private TextView stateView, weightView, fatView, bmiView, detailView;
    private ReadingsDb.Reading lastFinal;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_measure);
        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            getSupportActionBar().setTitle(getIntent().getStringExtra("name"));
        }

        stateView = findViewById(R.id.state);
        weightView = findViewById(R.id.weight);
        fatView = findViewById(R.id.fat);
        bmiView = findViewById(R.id.bmi);
        detailView = findViewById(R.id.detail);

        db = new ReadingsDb(this);
        profile = ScaleProfile.load(this);

        String address = getIntent().getStringExtra("address");
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || address == null) {
            stateView.setText("Bluetooth unavailable");
            return;
        }
        BluetoothDevice device;
        try {
            device = adapter.getRemoteDevice(address);
        } catch (Exception e) {
            stateView.setText("Bad device address");
            return;
        }

        findViewById(R.id.rescanBtn).setOnClickListener(v -> finish());

        session = new ScaleSession(this, profile, this);
        session.setX55aaExtended(getBooleanExtra());
        session.start(device);
    }

    private boolean getBooleanExtra() {
        return getIntent().getBooleanExtra("x55aaExtended", false);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    protected void onDestroy() {
        if (session != null) session.close();
        super.onDestroy();
    }

    @Override
    public void onState(String line) {
        runOnUiThread(() -> stateView.setText(line));
    }

    @Override
    public void onLive(float weightKg) {
        runOnUiThread(() -> {
            stateView.setText("Reading... step off when it locks");
            weightView.setText(formatWeight(weightKg));
        });
    }

    @Override
    public void onFinal(ReadingsDb.Reading r) {
        lastFinal = r;
        runOnUiThread(() -> {
            stateView.setText("Saved. Step off.");
            weightView.setText(formatWeight(r.weightKg));
            fatView.setText(r.bodyFat != null
                    ? "Body fat " + trim(r.bodyFat) + "%" : "No body fat (barefoot needed)");
            bmiView.setText(r.bmi != null ? "BMI " + trim(r.bmi) : "");
            StringBuilder sb = new StringBuilder();
            if (r.muscle != null) sb.append("Muscle ").append(trim(r.muscle)).append(" kg   ");
            if (r.water != null) sb.append("Water ").append(trim(r.water)).append("%   ");
            if (r.bone != null) sb.append("Bone ").append(trim(r.bone)).append(" kg   ");
            if (r.protein != null) sb.append("Protein ").append(trim(r.protein)).append("%   ");
            if (r.bmr != null) sb.append("BMR ").append(r.bmr).append(" kcal");
            detailView.setText(sb.toString().trim());
        });
        // persist off the UI thread's critical path
        new Thread(() -> {
            r.ts = System.currentTimeMillis();
            db.insert(r);
        }).start();
    }

    @Override
    public void onLog(String line) {
        runOnUiThread(() -> stateView.setText(line));
    }

    @Override
    public void onDisconnected(String reason) {
        runOnUiThread(() -> stateView.setText("Disconnected (" + reason + ")"));
    }

    private String formatWeight(float kg) {
        String unit = profile.unit;
        double v = kg;
        String suffix = "kg";
        switch (unit) {
            case "lb":
                v = kg * 2.2046226218;
                suffix = "lb";
                break;
            case "stlb": {
                double lbs = kg * 2.2046226218;
                int st = (int) (lbs / 14);
                double rem = lbs - st * 14.0;
                return st + " st " + String.format("%.1f", rem) + " lb";
            }
            case "st": {
                double lbs = kg * 2.2046226218;
                return String.format("%.2f", lbs / 14.0) + " st";
            }
            default:
                break;
        }
        return String.format("%.1f", v) + " " + suffix;
    }

    private static String trim(float v) {
        if (v == (long) v) return String.valueOf((long) v);
        return String.format("%.1f", v);
    }
}

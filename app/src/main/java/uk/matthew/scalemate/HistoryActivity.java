package uk.matthew.scalemate;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** Saved readings. */
public class HistoryActivity extends AppCompatActivity {

    private ReadingsDb db;
    private ReadingAdapter adapter;
    private final SimpleDateFormat fmt =
            new SimpleDateFormat("EEE d MMM yyyy, HH:mm", Locale.UK);
    private ScaleProfile profile;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_history);
        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            getSupportActionBar().setTitle("History");
        }
        profile = ScaleProfile.load(this);
        db = new ReadingsDb(this);
        RecyclerView rv = findViewById(R.id.list);
        rv.setLayoutManager(new LinearLayoutManager(this));
        adapter = new ReadingAdapter();
        rv.setAdapter(adapter);
        reload();
    }

    @Override
    protected void onResume() {
        super.onResume();
        reload();
    }

    private void reload() {
        List<ReadingsDb.Reading> rows = db.latest(500);
        adapter.set(rows);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) finish();
        return super.onOptionsItemSelected(item);
    }

    private class ReadingAdapter extends RecyclerView.Adapter<VH> {
        private List<ReadingsDb.Reading> rows = java.util.Collections.emptyList();

        void set(List<ReadingsDb.Reading> rows) {
            this.rows = rows;
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new VH(LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_reading, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int pos) {
            ReadingsDb.Reading r = rows.get(pos);
            h.top.setText(fmt.format(new Date(r.ts)));
            StringBuilder sb = new StringBuilder();
            sb.append(weightText(r.weightKg));
            if (r.bmi != null) sb.append("   BMI ").append(trim(r.bmi));
            if (r.bodyFat != null) sb.append("   Fat ").append(trim(r.bodyFat)).append('%');
            if (r.muscle != null) sb.append("   Muscle ").append(trim(r.muscle)).append("kg");
            if (r.water != null) sb.append("   Water ").append(trim(r.water)).append('%');
            if (r.bmr != null) sb.append("   BMR ").append(r.bmr);
            h.sub.setText(sb.toString());
            h.itemView.setOnLongClickListener(v -> {
                new MaterialAlertDialogBuilder(HistoryActivity.this)
                        .setTitle("Delete this reading?")
                        .setPositiveButton("Delete", (d, w) -> {
                            db.delete(r.id);
                            reload();
                        })
                        .setNegativeButton("Cancel", null)
                        .show();
                return true;
            });
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }
    }

    private String weightText(float kg) {
        switch (profile.unit) {
            case "lb": return String.format(Locale.UK, "%.1f lb", kg * 2.2046226218);
            case "stlb": {
                double lbs = kg * 2.2046226218;
                int st = (int) (lbs / 14);
                return st + " st " + String.format(Locale.UK, "%.1f", lbs - st * 14.0) + " lb";
            }
            case "st": return String.format(Locale.UK, "%.2f st", kg * 2.2046226218 / 14.0);
            default: return String.format(Locale.UK, "%.1f kg", kg);
        }
    }

    private static String trim(float v) {
        if (v == (long) v) return String.valueOf((long) v);
        return String.format(Locale.UK, "%.1f", v);
    }

    private static class VH extends RecyclerView.ViewHolder {
        final TextView top;
        final TextView sub;

        VH(View v) {
            super(v);
            top = v.findViewById(R.id.top);
            sub = v.findViewById(R.id.sub);
        }
    }
}

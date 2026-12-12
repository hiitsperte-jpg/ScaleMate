package uk.matthew.scalemate;

import android.os.Bundle;
import android.view.MenuItem;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.EditText;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.materialswitch.MaterialSwitch;

public class SettingsActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            getSupportActionBar().setTitle("Your profile");
        }

        ScaleProfile p = ScaleProfile.load(this);
        AutoCompleteTextView sex = findViewById([link removed]);
        sex.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1,
                new String[]{"male", "female"}));
        sex.setText([link removed] == Sex.FEMALE ? "female" : "male", false);

        EditText age = findViewById(R.id.age);
        age.setText(String.valueOf(p.age));
        EditText height = findViewById(R.id.height);
        height.setText(String.valueOf((int) Math.round(p.heightM * 100)));
        MaterialSwitch athlete = findViewById(R.id.athlete);
        athlete.setChecked(p.athlete);

        AutoCompleteTextView unit = findViewById(R.id.unit);
        unit.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1,
                new String[]{"kg", "lb", "stlb", "st"}));
        unit.setText(p.unit, false);

        MaterialButton save = findViewById(R.id.save);
        save.setOnClickListener(v -> {
            try {
                int a = Integer.parseInt(age.getText().toString().trim());
                float h = Float.parseFloat(height.getText().toString().trim());
                if (a < 2 || a > 120 || h < 80 || h > 250) throw new NumberFormatException();
                ScaleProfile.save(this, sex.getText().toString(), a, h,
                        athlete.isChecked(), unit.getText().toString());
                Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show();
                finish();
            } catch (Exception e) {
                Toast.makeText(this, "Check age (2-120) and height (80-250 cm)",
                        Toast.LENGTH_SHORT).show();
            }
        });
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) finish();
        return super.onOptionsItemSelected(item);
    }
}

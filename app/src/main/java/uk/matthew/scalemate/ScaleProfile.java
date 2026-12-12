package uk.matthew.scalemate;

import android.content.Context;
import android.content.SharedPreferences;

/** User profile + unit, stored in SharedPreferences. */
public final class ScaleProfile {

    public final Sex sexType;
    public final int age;
    public final double heightM; // metres, exact
    public final boolean athlete;
    public final String unit;    // "kg", "lb", "stlb", "st"

    private ScaleProfile(Sex sex, int age, double heightM, boolean athlete, String unit) {
        this.sexType = sex; this.age = age; this.heightM = heightM;
        this.athlete = athlete; this.unit = unit;
    }

    public static ScaleProfile load(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences("scalemate", Context.MODE_PRIVATE);
        Sex sex = Sex.fromName(p.getString("sex", "male"));
        int age = p.getInt("age", 25);
        float heightCm = p.getFloat("height_cm", 175f);
        boolean athlete = p.getBoolean("athlete", false);
        String unit = p.getString("unit", "kg");
        return new ScaleProfile(sex, age, heightCm / 100.0, athlete, unit);
    }

    public static void save(Context ctx, String sexName, int age, float heightCm,
            boolean athlete, String unit) {
        SharedPreferences p = ctx.getSharedPreferences("scalemate", Context.MODE_PRIVATE);
        p.edit()
                .putString("sex", sexName)
                .putInt("age", age)
                .putFloat("height_cm", heightCm)
                .putBoolean("athlete", athlete)
                .putString("unit", unit)
                .apply();
    }

    /** QN unit byte: 1 kg, 2 lb, 8 st:lb, 16 st. */
    public int qnUnitByte() {
        switch (unit) {
            case "lb": return 2;
            case "stlb": return 8;
            case "st": return 16;
            default: return 1;
        }
    }

    /** 0x55aa unit code: 1 kg, 2 lb, 3 st:lb, 4 st. */
    public int x55aaUnitCode() {
        switch (unit) {
            case "lb": return 2;
            case "stlb": return 3;
            case "st": return 4;
            default: return 1;
        }
    }
}

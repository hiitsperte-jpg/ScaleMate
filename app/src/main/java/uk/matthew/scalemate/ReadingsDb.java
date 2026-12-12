package uk.matthew.scalemate;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

/** Local history of saved readings. Nothing leaves the phone. */
public final class ReadingsDb extends SQLiteOpenHelper {

    public static final class Reading {
        public long id;
        public long ts;
        public float weightKg;
        public Float bodyFat;
        public Float bmi;
        public Float muscle;
        public Float water;
        public Float bone;
        public Float protein;
        public Integer bmr;
        public Integer resistance;
        public String source;
    }

    private static final String NAME = "scalemate.db";
    private static final int VERSION = 1;

    public ReadingsDb(Context ctx) {
        super(ctx, NAME, null, VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE readings (id INTEGER PRIMARY KEY AUTOINCREMENT, "
                + "ts INTEGER, weight_kg REAL, body_fat REAL, bmi REAL, muscle REAL, "
                + "water REAL, bone REAL, protein REAL, bmr INTEGER, resistance INTEGER, "
                + "source TEXT)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldV, int newV) {
        db.execSQL("DROP TABLE IF EXISTS readings");
        onCreate(db);
    }

    public long insert(Reading r) {
        ContentValues v = new ContentValues();
        v.put("ts", r.ts);
        v.put("weight_kg", r.weightKg);
        v.put("body_fat", r.bodyFat);
        v.put("bmi", r.bmi);
        v.put("muscle", r.muscle);
        v.put("water", r.water);
        v.put("bone", r.bone);
        v.put("protein", r.protein);
        v.put("bmr", r.bmr);
        v.put("resistance", r.resistance);
        v.put("source", r.source);
        return getWritableDatabase().insert("readings", null, v);
    }

    public List<Reading> latest(int limit) {
        List<Reading> out = new ArrayList<>();
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT id, ts, weight_kg, body_fat, bmi, muscle, water, bone, protein, "
                        + "bmr, resistance, source FROM readings ORDER BY ts DESC LIMIT "
                        + limit, null);
        try {
            while (c.moveToNext()) {
                Reading r = new Reading();
                r.id = c.getLong(0);
                r.ts = c.getLong(1);
                r.weightKg = c.getFloat(2);
                if (!c.isNull(3)) r.bodyFat = c.getFloat(3);
                if (!c.isNull(4)) r.bmi = c.getFloat(4);
                if (!c.isNull(5)) r.muscle = c.getFloat(5);
                if (!c.isNull(6)) r.water = c.getFloat(6);
                if (!c.isNull(7)) r.bone = c.getFloat(7);
                if (!c.isNull(8)) r.protein = c.getFloat(8);
                if (!c.isNull(9)) r.bmr = c.getInt(9);
                if (!c.isNull(10)) r.resistance = c.getInt(10);
                r.source = c.getString(11);
                out.add(r);
            }
        } finally {
            c.close();
        }
        return out;
    }

    public void delete(long id) {
        getWritableDatabase().delete("readings", "id=?", new String[]{String.valueOf(id)});
    }
}

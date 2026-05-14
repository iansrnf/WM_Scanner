package com.gscwd.wmscanner;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

public final class MeterDatabaseHelper extends SQLiteOpenHelper {
    private static final String DATABASE_NAME = "wm_scanner.db";
    private static final int DATABASE_VERSION = 1;

    static final String TABLE_READINGS = "meter_readings";
    static final String COLUMN_ID = "_id";
    static final String COLUMN_READING = "reading";
    static final String COLUMN_SOURCE = "source";
    static final String COLUMN_CREATED_AT = "created_at";

    static final String SOURCE_CALIBRATION = "calibration";
    static final String SOURCE_SCAN = "scan";

    MeterDatabaseHelper(Context context) {
        super(context, DATABASE_NAME, null, DATABASE_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + TABLE_READINGS + " ("
                + COLUMN_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, "
                + COLUMN_READING + " INTEGER NOT NULL, "
                + COLUMN_SOURCE + " TEXT NOT NULL, "
                + COLUMN_CREATED_AT + " INTEGER NOT NULL"
                + ")");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        db.execSQL("DROP TABLE IF EXISTS " + TABLE_READINGS);
        onCreate(db);
    }

    long insertReading(int reading, String source) {
        ContentValues values = new ContentValues();
        values.put(COLUMN_READING, reading);
        values.put(COLUMN_SOURCE, source);
        values.put(COLUMN_CREATED_AT, System.currentTimeMillis());
        return getWritableDatabase().insert(TABLE_READINGS, null, values);
    }

    Integer getLatestReading() {
        try (Cursor cursor = getReadableDatabase().query(
                TABLE_READINGS,
                new String[]{COLUMN_READING},
                null,
                null,
                null,
                null,
                COLUMN_ID + " DESC",
                "1"
        )) {
            if (cursor.moveToFirst()) {
                return cursor.getInt(0);
            }
            return null;
        }
    }

    Cursor getAllReadings() {
        return getReadableDatabase().query(
                TABLE_READINGS,
                new String[]{COLUMN_ID, COLUMN_READING, COLUMN_SOURCE, COLUMN_CREATED_AT},
                null,
                null,
                null,
                null,
                COLUMN_ID + " DESC"
        );
    }
}

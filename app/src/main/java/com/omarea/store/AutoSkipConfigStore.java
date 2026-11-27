package com.omarea.store;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.content.ContentValues;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

public class AutoSkipConfigStore extends SQLiteOpenHelper {
    private static final int DB_VERSION = 1;
    private static final Object RULES_LOCK = new Object();
    private static volatile Map<String, String> rules = Collections.emptyMap();

    public AutoSkipConfigStore(Context context) {
        super(context, "auto_skip_config", null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("create table auto_skip_ids(activity text primary key, viewId text)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
    }

    public static String getCachedViewId(String activity) {
        return rules.get(activity);
    }

    public void loadRules() {
        synchronized (RULES_LOCK) {
            try (Cursor cursor = getReadableDatabase().rawQuery(
                    "select activity, viewId from auto_skip_ids", null)) {
                Map<String, String> loaded = new HashMap<>();
                while (cursor.moveToNext()) {
                    String activity = cursor.getString(0);
                    String viewId = cursor.getString(1);
                    if (activity != null && viewId != null) loaded.put(activity, viewId);
                }
                rules = Collections.unmodifiableMap(loaded);
            }
        }
    }

    public void replaceRules(Map<String, String> newRules) {
        synchronized (RULES_LOCK) {
            Map<String, String> snapshot = new HashMap<>(newRules);
            SQLiteDatabase db = getWritableDatabase();
            db.beginTransaction();
            try {
                db.delete("auto_skip_ids", null, null);
                ContentValues values = new ContentValues(2);
                for (Map.Entry<String, String> rule : snapshot.entrySet()) {
                    values.put("activity", rule.getKey());
                    values.put("viewId", rule.getValue());
                    db.insertOrThrow("auto_skip_ids", null, values);
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
            rules = Collections.unmodifiableMap(snapshot);
        }
    }
}


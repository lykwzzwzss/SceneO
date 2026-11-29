package com.omarea.store;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import com.omarea.model.ChargeSpeedHistory;
import com.omarea.model.ChargeTimeHistory;

import java.util.ArrayList;

public class ChargeSpeedStore extends SQLiteOpenHelper {
    private static final int DB_VERSION = 2;

    public ChargeSpeedStore(Context context) {
        super(context, "charge_history2", null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        try {
            db.execSQL("create table charge_history(" +
                    "id INTEGER primary key AUTOINCREMENT, " +
                    "time INTEGER, " +
                    "io INTEGER, " +
                    "capacity INTEGER, " +
                    "temperature REAL, duration_ms INTEGER NOT NULL DEFAULT 1000" +
                    ")");
            db.execSQL("create table charge_import_state (id INTEGER PRIMARY KEY, batch TEXT NOT NULL)");
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            db.execSQL("alter table charge_history add column duration_ms INTEGER NOT NULL DEFAULT 1000");
            db.execSQL("create table charge_import_state (id INTEGER PRIMARY KEY, batch TEXT NOT NULL)");
        }
    }

    // 获取总充入电量
    public int getSum() {
        int total = 0;
        try (Cursor cursor = this.getReadableDatabase().rawQuery("select sum(io * duration_ms) as total from charge_history", new String[]{})) {
            while (cursor.moveToNext()) {
                total = (int) (cursor.getLong(cursor.getColumnIndex("total")) / 3600000L);
            }
        } catch (Exception ignored) {
        }
        return total;
    }

    public ArrayList<ChargeSpeedHistory> statistics() {
        ArrayList<ChargeSpeedHistory> histories = new ArrayList<>();
        try (Cursor cursor = this.getReadableDatabase().rawQuery("select capacity, avg(io) as io from charge_history group by capacity order by capacity", new String[]{})) {
            while (cursor.moveToNext()) {
                histories.add(new ChargeSpeedHistory() {{
                    capacity = cursor.getInt(cursor.getColumnIndex("capacity"));
                    io = cursor.getLong(cursor.getColumnIndex("io"));
                }});
            }
        } catch (Exception ignored) {
        }
        return histories;
    }

    public ArrayList<ChargeSpeedHistory> getTemperature() {
        ArrayList<ChargeSpeedHistory> histories = new ArrayList<>();
        try (Cursor cursor = this.getReadableDatabase().rawQuery("select capacity, max(temperature) as temperature from charge_history group by capacity", new String[]{})) {
            while (cursor.moveToNext()) {
                histories.add(new ChargeSpeedHistory() {{
                    capacity = cursor.getInt(cursor.getColumnIndex("capacity"));
                    temperature = cursor.getLong(cursor.getColumnIndex("temperature"));
                }});
            }
        } catch (Exception ignored) {
        }
        return histories;
    }

    public ArrayList<ChargeTimeHistory> chargeTime() {
        ArrayList<ChargeTimeHistory> histories = new ArrayList<>();
        try (Cursor cursor = this.getReadableDatabase().rawQuery("select capacity, min(time) as start_time, max(time) as end_time from charge_history group by capacity", new String[]{})) {
            while (cursor.moveToNext()) {
                histories.add(new ChargeTimeHistory() {{
                    startTime = cursor.getLong(cursor.getColumnIndex("start_time"));
                    endTime = cursor.getLong(cursor.getColumnIndex("end_time"));
                    capacity = cursor.getInt(cursor.getColumnIndex("capacity"));
                }});
            }
        } catch (Exception ex) {
            ex.getMessage();
        }
        return histories;
    }

    public boolean addHistory(long io, int capacity, double temperature) {
        return addHistoryAt(System.currentTimeMillis(), io, capacity, temperature);
    }

    public boolean addHistoryAt(long timeMs, long io, int capacity, double temperature) {
        SQLiteDatabase database = getWritableDatabase();
        database.beginTransaction();
        try {
            database.execSQL("insert into charge_history(time, io, capacity, temperature) values (?, ?, ?, ?)", new Object[]{
                    timeMs,
                    io,
                    capacity,
                    temperature
            });
            database.setTransactionSuccessful();
            return true;
        } catch (Exception ex) {
            return false;
        } finally {
            database.endTransaction();
        }
    }

    public static class ChargeSample {
        public final long timeMs;
        public final long io;
        public final int capacity;
        public final double temperature;
        public final long durationMs;

        public ChargeSample(long timeMs, long io, int capacity, double temperature, long durationMs) {
            this.timeMs = timeMs;
            this.io = io;
            this.capacity = capacity;
            this.temperature = temperature;
            this.durationMs = durationMs;
        }
    }

    public boolean importBatch(String batch, boolean newSession, java.util.List<ChargeSample> samples) {
        SQLiteDatabase database = getWritableDatabase();
        database.beginTransaction();
        try {
            try (Cursor cursor = database.rawQuery("select batch from charge_import_state where id = 1", null)) {
                if (cursor.moveToFirst() && batch.equals(cursor.getString(0))) {
                    database.setTransactionSuccessful();
                    return true;
                }
            }
            if (newSession) {
                database.delete("charge_history", null, null);
            }
            for (ChargeSample sample : samples) {
                database.execSQL(
                        "insert into charge_history(time, io, capacity, temperature, duration_ms) values (?, ?, ?, ?, ?)",
                        new Object[]{ sample.timeMs, sample.io, sample.capacity, sample.temperature, sample.durationMs });
            }
            database.execSQL("insert or replace into charge_import_state(id, batch) values (1, ?)", new Object[]{ batch });
            database.setTransactionSuccessful();
            return true;
        } catch (Exception ex) {
            return false;
        } finally {
            database.endTransaction();
        }
    }

    public int lastCapacity() {
        try {
            SQLiteDatabase sqLiteDatabase = this.getReadableDatabase();
            final Cursor cursor = sqLiteDatabase.rawQuery("select max(capacity) AS capacity from charge_history", new String[]{});
            try {
                if (cursor.moveToNext()) {
                    return cursor.getInt(0);
                }
            } finally {
                // 只关 Cursor：sqLiteDatabase 是 SQLiteOpenHelper 缓存的共享连接
                cursor.close();
            }
        } catch (Exception ignored) {
        }
        return 0;
    }

    public boolean clearAll() {
        try {
            SQLiteDatabase database = getWritableDatabase();
            database.execSQL("delete from  charge_history", new String[]{});
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    public boolean handleConflics(int capacity) {
        try {
            SQLiteDatabase database = getWritableDatabase();
            database.execSQL("delete from charge_history where capacity >= ?", new Object[]{
                    capacity
            });
            return true;
        } catch (Exception ex) {
            return false;
        }
    }
}


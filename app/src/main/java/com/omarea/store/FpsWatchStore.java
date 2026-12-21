package com.omarea.store;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import com.omarea.model.FpsWatchSession;

import java.util.ArrayList;

public class FpsWatchStore extends SQLiteOpenHelper {
    private static final int DB_VERSION = 4;
    private static final String TAG = "FpsWatchStore";

    public FpsWatchStore(Context context) {
        super(context, "fps_watch_log2", null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        try {
            db.execSQL("create table session(" +
                    "id INTEGER primary key, " +
                    "package_name text," +
                    "time_begin INTEGER default(-1)," +
                    "time_end INTEGER default(-1)," +
                    "uperf_status text default('')," +
                    "asopt_status text default('')" +
                    ")");
            db.execSQL("create table fps_history(" +
                    "id INTEGER primary key AUTOINCREMENT," +
                    "time INTEGER," +
                    "session INTEGER," +
                    "fps REAL," +
                    "cpu_load REAL," +
                    "gpu_load REAL," +
                    "capacity INTEGER," +
                    "temperature REAL," +
                    "power_mode text," +
                    "power_mw REAL default(-1)," +
                    "cpu_freq INTEGER default(-1)," +
                    "gpu_freq INTEGER default(-1)," +
                    "is_idle INTEGER default(-1)," +
                    "jank_count INTEGER default(0)" +
                    ")");
            createSessionIndex(db);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            String[] alterSqls = new String[]{
                    "alter table session add column uperf_status text default('')",
                    "alter table session add column asopt_status text default('')",
                    "alter table fps_history add column power_mw REAL default(-1)",
                    "alter table fps_history add column cpu_freq INTEGER default(-1)",
                    "alter table fps_history add column gpu_freq INTEGER default(-1)"
            };
            for (String sql : alterSqls) {
                try {
                    db.execSQL(sql);
                } catch (Exception ignored) {
                }
            }
        }
        if (oldVersion < 3) {
            String[] alterSqlsV3 = new String[]{
                    "alter table fps_history add column is_idle INTEGER default(-1)",
                    "alter table fps_history add column jank_count INTEGER default(0)"
            };
            for (String sql : alterSqlsV3) {
                try {
                    db.execSQL(sql);
                } catch (Exception ignored) {
                }
            }
        }
        if (oldVersion < 4) {
            // v4：为按会话查询补索引，避免每次打开详细曲线都全表扫描 fps_history。
            try {
                createSessionIndex(db);
            } catch (Exception ignored) {
            }
        }
    }

    private static void createSessionIndex(SQLiteDatabase db) {
        db.execSQL("create index if not exists idx_fps_history_session on fps_history(session)");
    }

    // 获取总充入电量
    public int getSum() {
        return 0;
    }

    // 列举会话
    public ArrayList<FpsWatchSession> sessions() {
        ArrayList<FpsWatchSession> histories = new ArrayList<>();
        SQLiteDatabase sqLiteDatabase = null;
        Cursor cursor = null;
        try {
            sqLiteDatabase = this.getReadableDatabase();
            cursor = sqLiteDatabase.rawQuery(
                    "select s.*, count(h.id) as sample_count, " +
                            "coalesce(avg(case when (h.is_idle is null or h.is_idle != 1) and h.fps >= 5 then h.fps end), avg(h.fps)) as avg_fps " +
                            "from session s left join fps_history h on s.id = h.session " +
                            "group by s.id",
                    new String[]{}
            );
            while (cursor.moveToNext()) {
                final Cursor c = cursor;
                histories.add(new FpsWatchSession() {{
                    sessionId = c.getLong(c.getColumnIndex("id"));
                    packageName = c.getString(c.getColumnIndex("package_name"));
                    beginTime = c.getLong(c.getColumnIndex("time_begin"));
                    int endIdx = c.getColumnIndex("time_end");
                    if (endIdx >= 0 && !c.isNull(endIdx)) {
                        endTime = c.getLong(endIdx);
                    }
                    int uperfIdx = c.getColumnIndex("uperf_status");
                    if (uperfIdx >= 0 && !c.isNull(uperfIdx)) {
                        uperfStatus = c.getString(uperfIdx);
                    }
                    int asoptIdx = c.getColumnIndex("asopt_status");
                    if (asoptIdx >= 0 && !c.isNull(asoptIdx)) {
                        asoptStatus = c.getString(asoptIdx);
                    }
                    int countIdx = c.getColumnIndex("sample_count");
                    if (countIdx >= 0 && !c.isNull(countIdx)) {
                        sampleCount = c.getInt(countIdx);
                    }
                    int avgIdx = c.getColumnIndex("avg_fps");
                    if (avgIdx >= 0 && !c.isNull(avgIdx)) {
                        avgFps = c.getFloat(avgIdx);
                    }
                }});
            }
        } catch (Exception ignored) {
        } finally {
            // 只关 Cursor：sqLiteDatabase 是 SQLiteOpenHelper 缓存的共享连接
            if (cursor != null) {
                cursor.close();
            }
        }
        return histories;
    }

    // 获取会话的详情（帧率）
    public ArrayList<Float> sessionFpsData(long sessionId) {
        ArrayList<Float> histories = new ArrayList<>();
        try {
            SQLiteDatabase sqLiteDatabase = this.getReadableDatabase();
            final Cursor cursor = sqLiteDatabase.rawQuery("select fps from fps_history where session = ?", new String[]{
                    "" + sessionId
            });
            while (cursor.moveToNext()) {
                histories.add(cursor.getFloat(0));
            }
            cursor.close();
            // 只关 Cursor：sqLiteDatabase 是 SQLiteOpenHelper 缓存的共享连接
        } catch (Exception ignored) {

        }
        return histories;
    }

    // 获取会话的详情（温度）
    public ArrayList<Float> sessionTemperatureData(long sessionId) {
        ArrayList<Float> histories = new ArrayList<>();
        try {
            SQLiteDatabase sqLiteDatabase = this.getReadableDatabase();
            final Cursor cursor = sqLiteDatabase.rawQuery("select temperature from fps_history where session = ?", new String[]{
                    "" + sessionId
            });
            while (cursor.moveToNext()) {
                histories.add(cursor.getFloat(0));
            }
            cursor.close();
            // 只关 Cursor：sqLiteDatabase 是 SQLiteOpenHelper 缓存的共享连接
        } catch (Exception ignored) {

        }
        return histories;
    }

    // 获取会话的详情（CPU 负载）
    public ArrayList<Float> sessionCpuLoadData(long sessionId) {
        ArrayList<Float> histories = new ArrayList<>();
        try {
            SQLiteDatabase sqLiteDatabase = this.getReadableDatabase();
            final Cursor cursor = sqLiteDatabase.rawQuery("select cpu_load from fps_history where session = ?", new String[]{
                    "" + sessionId
            });
            while (cursor.moveToNext()) {
                histories.add(cursor.getFloat(0));
            }
            cursor.close();
            // 只关 Cursor：sqLiteDatabase 是 SQLiteOpenHelper 缓存的共享连接
        } catch (Exception ignored) {

        }
        return histories;
    }

    // 获取会话的详情（GPU 负载）
    public ArrayList<Float> sessionGpuLoadData(long sessionId) {
        ArrayList<Float> histories = new ArrayList<>();
        try {
            SQLiteDatabase sqLiteDatabase = this.getReadableDatabase();
            final Cursor cursor = sqLiteDatabase.rawQuery("select gpu_load from fps_history where session = ?", new String[]{
                    "" + sessionId
            });
            while (cursor.moveToNext()) {
                histories.add(cursor.getFloat(0));
            }
            cursor.close();
            // 只关 Cursor：sqLiteDatabase 是 SQLiteOpenHelper 缓存的共享连接
        } catch (Exception ignored) {

        }
        return histories;
    }

    // 获取会话的详情（电量）
    public ArrayList<Float> sessionCapacityData(long sessionId) {
        ArrayList<Float> histories = new ArrayList<>();
        try {
            SQLiteDatabase sqLiteDatabase = this.getReadableDatabase();
            final Cursor cursor = sqLiteDatabase.rawQuery("select capacity from fps_history where session = ?", new String[]{
                    "" + sessionId
            });
            while (cursor.moveToNext()) {
                histories.add(cursor.getFloat(0));
            }
            cursor.close();
            // 只关 Cursor：sqLiteDatabase 是 SQLiteOpenHelper 缓存的共享连接
        } catch (Exception ignored) {

        }
        return histories;
    }

    // 获取会话中的平静帧率
    public float sessionAvgFps(long sessionId) {
        float result = 0;
        try {
            SQLiteDatabase sqLiteDatabase = this.getReadableDatabase();
            final Cursor cursor = sqLiteDatabase.rawQuery("select avg(fps) from fps_history where session = ?", new String[]{
                    "" + sessionId
            });
            while (cursor.moveToNext()) {
                result = cursor.getFloat(0);
            }
            cursor.close();
            // 只关 Cursor：sqLiteDatabase 是 SQLiteOpenHelper 缓存的共享连接
        } catch (Exception ignored) {

        }
        return result;
    }

    // 获取会话中的最低帧率
    public float sessionMinFps(long sessionId) {
        float result = 0;
        try {
            SQLiteDatabase sqLiteDatabase = this.getReadableDatabase();
            final Cursor cursor = sqLiteDatabase.rawQuery("select min(fps) from fps_history where session = ?", new String[]{
                    "" + sessionId
            });
            while (cursor.moveToNext()) {
                result = cursor.getFloat(0);
            }
            cursor.close();
            // 只关 Cursor：sqLiteDatabase 是 SQLiteOpenHelper 缓存的共享连接
        } catch (Exception ignored) {

        }
        return result;
    }

    // 获取会话中的最高帧率
    public float sessionMaxFps(long sessionId) {
        float result = 0;
        try {
            SQLiteDatabase sqLiteDatabase = this.getReadableDatabase();
            final Cursor cursor = sqLiteDatabase.rawQuery("select max(fps) from fps_history where session = ?", new String[]{
                    "" + sessionId
            });
            while (cursor.moveToNext()) {
                result = cursor.getFloat(0);
            }
            cursor.close();
            // 只关 Cursor：sqLiteDatabase 是 SQLiteOpenHelper 缓存的共享连接
        } catch (Exception ignored) {

        }
        return result;
    }

    // 创建会话
    public long createSession(String packageName) {
        SQLiteDatabase database = getWritableDatabase();
        database.beginTransaction();
        long time = System.currentTimeMillis();
        try {
            database.execSQL("insert into session(id, package_name, time_begin) values (?, ?, ?)", new Object[]{
                    time,
                    packageName,
                    time
            });
            database.setTransactionSuccessful();
            return time;
        } catch (Exception ex) {
            return -1;
        } finally {
            database.endTransaction();
        }
    }

    // 获取会话的详情（功率 mW）
    public ArrayList<Float> sessionPowerData(long sessionId) {
        return queryFloatColumn("select power_mw from fps_history where session = ?", sessionId);
    }

    // 获取会话的详情（CPU 大核频率 MHz）
    public ArrayList<Float> sessionCpuFreqData(long sessionId) {
        return queryFloatColumn("select cpu_freq from fps_history where session = ?", sessionId);
    }

    // 获取会话的详情（GPU 频率 MHz）
    public ArrayList<Float> sessionGpuFreqData(long sessionId) {
        return queryFloatColumn("select gpu_freq from fps_history where session = ?", sessionId);
    }

    // 获取会话的详情（图层静止标记：-1未知 / 0活跃 / 1静止）
    public ArrayList<Integer> sessionIdleFlags(long sessionId) {
        return queryIntColumn("select is_idle from fps_history where session = ?", sessionId, -1);
    }

    // 获取会话的详情（每秒 Jank 次数）
    public ArrayList<Integer> sessionJankData(long sessionId) {
        return queryIntColumn("select jank_count from fps_history where session = ?", sessionId, 0);
    }

    private ArrayList<Integer> queryIntColumn(String sql, long sessionId, int defaultVal) {
        ArrayList<Integer> histories = new ArrayList<>();
        try {
            SQLiteDatabase sqLiteDatabase = this.getReadableDatabase();
            final Cursor cursor = sqLiteDatabase.rawQuery(sql, new String[]{"" + sessionId});
            while (cursor.moveToNext()) {
                histories.add(cursor.isNull(0) ? defaultVal : cursor.getInt(0));
            }
            cursor.close();
            // 只关 Cursor：sqLiteDatabase 是 SQLiteOpenHelper 缓存的共享连接
        } catch (Exception ignored) {
        }
        return histories;
    }

    private ArrayList<Float> queryFloatColumn(String sql, long sessionId) {
        ArrayList<Float> histories = new ArrayList<>();
        try {
            SQLiteDatabase sqLiteDatabase = this.getReadableDatabase();
            final Cursor cursor = sqLiteDatabase.rawQuery(sql, new String[]{"" + sessionId});
            while (cursor.moveToNext()) {
                histories.add(cursor.isNull(0) ? -1f : cursor.getFloat(0));
            }
            cursor.close();
            // 只关 Cursor：sqLiteDatabase 是 SQLiteOpenHelper 缓存的共享连接
        } catch (Exception ignored) {
        }
        return histories;
    }

    // 更新会话结束时间与调度诊断
    public synchronized void updateSessionSummary(long sessionId, long endTime, String uperfStatus, String asoptStatus) {
        SQLiteDatabase database = getWritableDatabase();
        database.beginTransaction();
        try {
            database.execSQL(
                    "update session set time_end = ?, uperf_status = ?, asopt_status = ? where id = ?",
                    new Object[]{endTime, uperfStatus != null ? uperfStatus : "", asoptStatus != null ? asoptStatus : "", sessionId}
            );
            database.setTransactionSuccessful();
        } catch (Exception ignored) {
        } finally {
            database.endTransaction();
        }
    }

    // 添加记录（兼容旧签名）
    public boolean addHistory(long session, float fps, double cpuLoad, double gpuLoad, int capacity, double temperature, String powerMode) {
        return addHistory(session, fps, cpuLoad, gpuLoad, capacity, temperature, powerMode, -1.0, -1, -1);
    }

    // 添加记录（含功耗与频率，兼容旧签名）
    public boolean addHistory(long session, float fps, double cpuLoad, double gpuLoad, int capacity, double temperature, String powerMode, double powerMw, int cpuFreqMhz, int gpuFreqMhz) {
        return addHistory(session, fps, cpuLoad, gpuLoad, capacity, temperature, powerMode, powerMw, cpuFreqMhz, gpuFreqMhz, -1, 0);
    }

    // 添加记录（含功耗、频率、静止标记与 Jank）
    public boolean addHistory(long session, float fps, double cpuLoad, double gpuLoad, int capacity, double temperature, String powerMode, double powerMw, int cpuFreqMhz, int gpuFreqMhz, int isIdle, int jankCount) {
        SQLiteDatabase database = getWritableDatabase();
        database.beginTransaction();
        try {
            database.execSQL("insert into fps_history(time, session, fps, cpu_load, gpu_load, capacity, temperature, power_mode, power_mw, cpu_freq, gpu_freq, is_idle, jank_count) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", new Object[]{
                System.currentTimeMillis(),
                session,
                fps,
                cpuLoad,
                gpuLoad,
                capacity,
                temperature,
                powerMode,
                powerMw,
                cpuFreqMhz,
                gpuFreqMhz,
                isIdle,
                jankCount
            });
            database.setTransactionSuccessful();
            return true;
        } catch (Exception ex) {
            return false;
        } finally {
            database.endTransaction();
        }
    }

    // 清空全部数据（单事务：两张表要么一起清空，要么都不动）
    public boolean clearAll() {
        SQLiteDatabase database = getWritableDatabase();
        database.beginTransaction();
        try {
            database.execSQL("delete from session", new String[]{});
            database.execSQL("delete from fps_history", new String[]{});
            database.setTransactionSuccessful();
            return true;
        } catch (Exception ex) {
            android.util.Log.w(TAG, "clearAll failed", ex);
            return false;
        } finally {
            database.endTransaction();
        }
    }

    // 删除会话记录（单事务：避免只删掉 session 留下孤儿采样行）
    public boolean deleteSession(long sessionId) {
        SQLiteDatabase database = getWritableDatabase();
        database.beginTransaction();
        try {
            database.execSQL("delete from session where id = ?", new Object[]{
                sessionId
            });
            database.execSQL("delete from fps_history where session = ?", new Object[]{
                sessionId
            });
            database.setTransactionSuccessful();
            return true;
        } catch (Exception ex) {
            android.util.Log.w(TAG, "deleteSession failed: " + sessionId, ex);
            return false;
        } finally {
            database.endTransaction();
        }
    }
}

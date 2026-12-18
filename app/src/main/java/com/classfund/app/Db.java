package com.classfund.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Offline SQLite store. Existing v1 tables are retained; upgrades are additive only. */
public final class Db extends SQLiteOpenHelper {
    private static final String DB_NAME = "classfund.db";
    private static final int DB_VERSION = 2;

    public Db(Context context) { super(context, DB_NAME, null, DB_VERSION); }

    @Override public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE members (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL CHECK(length(trim(name))>0), fee INTEGER NOT NULL DEFAULT 0 CHECK(fee>=0), active INTEGER NOT NULL DEFAULT 1 CHECK(active IN (0,1)))");
        db.execSQL("CREATE TABLE tx (id INTEGER PRIMARY KEY AUTOINCREMENT, type TEXT NOT NULL CHECK(type IN ('INCOME','EXPENSE')), member_id INTEGER, amount INTEGER NOT NULL CHECK(amount>0), note TEXT, created_at INTEGER NOT NULL, month_key TEXT NOT NULL, FOREIGN KEY(member_id) REFERENCES members(id) ON DELETE SET NULL)");
        createIndexes(db);
    }

    private void createIndexes(SQLiteDatabase db) {
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tx_month ON tx(month_key)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tx_member_month ON tx(member_id, month_key)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_members_active ON members(active, name)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // Never drop or recreate financial tables. v1 already has the required columns.
        if (oldVersion < 2) createIndexes(db);
    }

    public String month() { return new SimpleDateFormat("yyyy-MM", Locale.US).format(new Date()); }

    public long addMember(String name, long fee) {
        validateName(name); validateAmountOrZero(fee);
        ContentValues values = new ContentValues(); values.put("name", name.trim()); values.put("fee", fee);
        return getWritableDatabase().insertOrThrow("members", null, values);
    }

    public void updateMember(long id, String name, long fee) {
        validateName(name); validateAmountOrZero(fee);
        ContentValues values = new ContentValues(); values.put("name", name.trim()); values.put("fee", fee);
        int changed = getWritableDatabase().update("members", values, "id=? AND active=1", new String[]{String.valueOf(id)});
        if (changed != 1) throw new IllegalStateException("عضو برای ویرایش پیدا نشد.");
    }

    public void deactivate(long id) {
        ContentValues values = new ContentValues(); values.put("active", 0);
        getWritableDatabase().update("members", values, "id=?", new String[]{String.valueOf(id)});
    }

    public Cursor members() {
        return getReadableDatabase().rawQuery("SELECT id,name,fee FROM members WHERE active=1 ORDER BY name", null);
    }

    public long addTx(String type, Long memberId, long amount, String note) {
        if (!("INCOME".equals(type) || "EXPENSE".equals(type))) throw new IllegalArgumentException("نوع تراکنش نامعتبر است.");
        if (amount <= 0) throw new IllegalArgumentException("مبلغ باید بیشتر از صفر باشد.");
        if ("EXPENSE".equals(type) && memberId != null) throw new IllegalArgumentException("هزینه نباید به عضو متصل باشد.");
        SQLiteDatabase database = getWritableDatabase();
        database.beginTransaction();
        try {
            if (memberId != null) {
                Cursor check = database.rawQuery("SELECT 1 FROM members WHERE id=? AND active=1", new String[]{String.valueOf(memberId)});
                try { if (!check.moveToFirst()) throw new IllegalArgumentException("عضو فعال پیدا نشد."); }
                finally { check.close(); }
            }
            ContentValues values = new ContentValues();
            values.put("type", type);
            if (memberId == null) values.putNull("member_id"); else values.put("member_id", memberId);
            values.put("amount", amount);
            values.put("note", note == null ? "" : note.trim());
            values.put("created_at", System.currentTimeMillis());
            values.put("month_key", month());
            long id = database.insertOrThrow("tx", null, values);
            database.setTransactionSuccessful();
            return id;
        } finally { database.endTransaction(); }
    }

    public long sum(String type, String monthKey) {
        String sql = "SELECT COALESCE(SUM(amount),0) FROM tx WHERE type=?" + (monthKey == null ? "" : " AND month_key=?");
        String[] args = monthKey == null ? new String[]{type} : new String[]{type, monthKey};
        try (Cursor cursor = getReadableDatabase().rawQuery(sql, args)) {
            return cursor.moveToFirst() ? cursor.getLong(0) : 0L;
        }
    }

    public Cursor transactions(String monthKey) {
        String where = monthKey == null ? "" : "WHERE tx.month_key=? ";
        return getReadableDatabase().rawQuery("SELECT tx.id,tx.type,tx.amount,tx.note,tx.created_at,COALESCE(m.name,'عضو حذف‌شده/هزینه عمومی') FROM tx LEFT JOIN members m ON m.id=tx.member_id " + where + "ORDER BY tx.created_at DESC", monthKey == null ? null : new String[]{monthKey});
    }

    public Cursor membersWithPaid(String monthKey) {
        return getReadableDatabase().rawQuery("SELECT m.id,m.name,m.fee,COALESCE((SELECT SUM(t.amount) FROM tx t WHERE t.member_id=m.id AND t.type='INCOME' AND t.month_key=?),0) paid FROM members m WHERE m.active=1 ORDER BY m.name", new String[]{monthKey});
    }

    public void deleteTx(long id) { getWritableDatabase().delete("tx", "id=?", new String[]{String.valueOf(id)}); }

    private static void validateName(String name) {
        if (name == null || name.trim().isEmpty()) throw new IllegalArgumentException("نام را وارد کنید.");
    }
    private static void validateAmountOrZero(long amount) {
        if (amount < 0) throw new IllegalArgumentException("مبلغ نمی‌تواند منفی باشد.");
    }
}

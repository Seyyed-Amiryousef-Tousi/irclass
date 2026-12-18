package com.classfund.app;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.Executor;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** Main offline ClassFund screen. Authentication is required on every foreground session. */
public class MainActivity extends AppCompatActivity {
    private static final int PIN_MIN_LENGTH = 6;
    private static final int PBKDF2_ITERATIONS = 310000;

    private Db db;
    private SharedPreferences authPrefs;
    private LinearLayout root;
    private LinearLayout body;
    private String page = "خانه";
    private final int dark = 0xFF17352A;
    private final int background = 0xFFF3F8F5;
    private final int green = 0xFF16865B;
    private final NumberFormat numberFormat = NumberFormat.getInstance(new Locale("fa", "IR"));
    private boolean authenticated = false;
    private boolean authScreenActive = false;
    private boolean pendingPinFallback = false;
    private String pendingCsv = "";
    private ActivityResultLauncher<String> createCsvDocument;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setStatusBarColor(background);
        getWindow().setNavigationBarColor(0xFFFFFFFF);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        db = new Db(getApplicationContext());
        authPrefs = getSharedPreferences("classfund_admin_auth", MODE_PRIVATE);
        createCsvDocument = registerForActivityResult(new ActivityResultContracts.CreateDocument("text/csv"), this::writeCsvToUri);
        showLockedScreen();
        authenticateOrSetup();
    }

    @Override protected void onResume() {
        super.onResume();
        if (authPrefs != null && !authenticated && !authScreenActive) authenticateOrSetup();
        if (pendingPinFallback && !isFinishing()) {
            pendingPinFallback = false;
            showPinFallback();
        }
    }

    @Override protected void onStop() {
        // Do not preserve an authenticated session after the Activity leaves the foreground.
        authenticated = false;
        super.onStop();
    }

    private void authenticateOrSetup() {
        if (authScreenActive || authenticated || isFinishing()) return;
        authScreenActive = true;
        if (!authPrefs.contains("pin_hash") || !authPrefs.contains("pin_salt")) showAdminSetup();
        else startBiometricOrPin();
    }

    private void showLockedScreen() {
        root = vertical();
        root.setGravity(Gravity.CENTER);
        root.setPadding(28, 28, 28, 28);
        root.setBackgroundColor(background);
        TextView logo = text("ClassFund", 32, true);
        logo.setTextColor(green);
        logo.setGravity(Gravity.CENTER);
        root.addView(logo, matchWrap());
        TextView subtitle = text("مدیریت امن و آفلاین صندوق کلاس", 16, false);
        subtitle.setGravity(Gravity.CENTER);
        root.addView(subtitle, matchWrap());
        TextView lock = text("برای مشاهده اطلاعات مالی، هویت مدیر باید تأیید شود.", 14, false);
        lock.setGravity(Gravity.CENTER);
        lock.setPadding(8, 24, 8, 8);
        root.addView(lock, matchWrap());
        setContentView(root);
    }

    private void showAdminSetup() {
        LinearLayout box = vertical();
        box.setPadding(24, 8, 24, 8);
        EditText first = pinInput("رمز مدیر؛ حداقل ۶ رقم");
        EditText confirm = pinInput("تکرار رمز مدیر");
        box.addView(first, matchWrap());
        box.addView(confirm, matchWrap());
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("راه‌اندازی مدیر ClassFund")
                .setMessage("یک رمز عددی تعیین کنید. این رمز فقط به‌صورت هش نمک‌دار ذخیره می‌شود.")
                .setView(box)
                .setCancelable(false)
                .setNegativeButton("خروج", (d, w) -> finish())
                .setPositiveButton("ذخیره رمز", null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String a = first.getText().toString();
            String b = confirm.getText().toString();
            if (!isValidPin(a) || !a.equals(b)) {
                toast("رمزها باید یکسان و حداقل ۶ رقم باشند.");
                return;
            }
            if (!savePin(a)) {
                toast("ذخیره امن رمز انجام نشد؛ دوباره تلاش کنید.");
                return;
            }
            dialog.dismiss();
            authScreenActive = false;
            startBiometricOrPin();
        }));
        dialog.show();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
    }

    private boolean savePin(String pin) {
        PBEKeySpec spec = null;
        try {
            byte[] salt = new byte[16];
            new SecureRandom().nextBytes(salt);
            spec = new PBEKeySpec(pin.toCharArray(), salt, PBKDF2_ITERATIONS, 256);
            byte[] hash = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            String saltText = android.util.Base64.encodeToString(salt, android.util.Base64.NO_WRAP);
            String hashText = android.util.Base64.encodeToString(hash, android.util.Base64.NO_WRAP);
            return authPrefs.edit().putString("pin_salt", saltText).putString("pin_hash", hashText)
                    .putInt("pin_iterations", PBKDF2_ITERATIONS).commit();
        } catch (Exception e) {
            android.util.Log.e("ClassFundAuth", "Unable to save administrator PIN", e);
            return false;
        } finally {
            if (spec != null) spec.clearPassword();
        }
    }

    private boolean verifyPin(String pin) {
        PBEKeySpec spec = null;
        try {
            String saltText = authPrefs.getString("pin_salt", null);
            String expectedText = authPrefs.getString("pin_hash", null);
            if (saltText == null || expectedText == null || !isValidPin(pin)) return false;
            byte[] salt = android.util.Base64.decode(saltText, android.util.Base64.NO_WRAP);
            byte[] expected = android.util.Base64.decode(expectedText, android.util.Base64.NO_WRAP);
            int iterations = authPrefs.getInt("pin_iterations", PBKDF2_ITERATIONS);
            if (salt.length != 16 || expected.length != 32 || iterations < 100000) return false;
            spec = new PBEKeySpec(pin.toCharArray(), salt, iterations, 256);
            byte[] actual = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return MessageDigest.isEqual(expected, actual);
        } catch (Exception e) {
            android.util.Log.e("ClassFundAuth", "PIN verification failed", e);
            return false;
        } finally {
            if (spec != null) spec.clearPassword();
        }
    }

    private boolean isValidPin(String pin) {
        if (pin == null || pin.length() < PIN_MIN_LENGTH) return false;
        for (int i = 0; i < pin.length(); i++) if (pin.charAt(i) < '0' || pin.charAt(i) > '9') return false;
        return true;
    }

    private EditText pinInput(String hint) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        return input;
    }

    private void startBiometricOrPin() {
        if (isFinishing()) return;
        authScreenActive = true;
        BiometricManager manager = BiometricManager.from(this);
        int result = manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG);
        if (result != BiometricManager.BIOMETRIC_SUCCESS) {
            showPinFallback();
            return;
        }
        Executor executor = ContextCompat.getMainExecutor(this);
        BiometricPrompt prompt = new BiometricPrompt(this, executor, new BiometricPrompt.AuthenticationCallback() {
            @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                authenticated = true;
                authScreenActive = false;
                showApplication();
                toast("ورود مدیر تأیید شد.");
            }
            @Override public void onAuthenticationError(int code, CharSequence message) {
                authScreenActive = false;
                if (code == BiometricPrompt.ERROR_NEGATIVE_BUTTON || code == BiometricPrompt.ERROR_USER_CANCELED
                        || code == BiometricPrompt.ERROR_CANCELED || code == BiometricPrompt.ERROR_LOCKOUT
                        || code == BiometricPrompt.ERROR_LOCKOUT_PERMANENT) {
                    showPinFallback();
                } else {
                    toast("احراز هویت اثر انگشت در دسترس نیست؛ از رمز مدیر استفاده کنید.");
                    showPinFallback();
                }
            }
            @Override public void onAuthenticationFailed() {
                toast("اثر انگشت تطبیق داده نشد؛ دوباره تلاش کنید.");
            }
        });
        BiometricPrompt.PromptInfo info = new BiometricPrompt.PromptInfo.Builder()
                .setTitle("ورود مدیر به ClassFund")
                .setSubtitle("برای دسترسی به اطلاعات مالی، اثر انگشت را تأیید کنید.")
                .setNegativeButtonText("ورود با رمز مدیر")
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                .build();
        prompt.authenticate(info);
    }

    private void showPinFallback() {
        if (isFinishing() || isDestroyed()) return;
        authScreenActive = true;
        EditText pin = pinInput("رمز عددی مدیر");
        LinearLayout box = vertical();
        box.setPadding(24, 8, 24, 8);
        box.addView(pin, matchWrap());
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("ورود مدیر")
                .setMessage("برای باز کردن اطلاعات مالی، رمز مدیر را وارد کنید.")
                .setView(box)
                .setCancelable(false)
                .setPositiveButton("ورود", null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (verifyPin(pin.getText().toString())) {
                authenticated = true;
                authScreenActive = false;
                dialog.dismiss();
                showApplication();
                toast("ورود موفق بود.");
            } else {
                pin.setText("");
                pin.setError("رمز مدیر اشتباه است.");
            }
        }));
        dialog.show();
    }

    private void showApplication() {
        if (!authenticated || isFinishing()) return;
        try {
            renderPage();
        } catch (RuntimeException e) {
            android.util.Log.e("ClassFund", "Unable to open local database", e);
            showDatabaseError(e);
        }
    }

    private void showDatabaseError(Exception error) {
        root = vertical();
        root.setGravity(Gravity.CENTER);
        root.setPadding(24, 24, 24, 24);
        root.setBackgroundColor(background);
        TextView title = text("خطا در باز کردن اطلاعات برنامه", 20, true);
        root.addView(title, matchWrap());
        TextView detail = text("اطلاعات مالی حذف نشده‌اند. برنامه را ببندید و دوباره باز کنید. اگر خطا ادامه داشت، فایل دیتابیس را حذف نکنید و گزارش خطا را بررسی کنید.\n\n" + safe(error.getMessage()), 14, false);
        root.addView(detail, matchWrap());
        Button retry = button("تلاش دوباره");
        retry.setOnClickListener(v -> showApplication());
        root.addView(retry, matchWrap());
        setContentView(root);
    }

    @Override protected void onDestroy() {
        if (db != null) db.close();
        super.onDestroy();
    }

    private void renderPage() {
        root = vertical();
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        root.setBackgroundColor(background);
        root.setPadding(16, 16, 16, 10);

        TextView title = text("ClassFund | مدیریت مالی کلاس", 22, true);
        title.setTextColor(green);
        root.addView(title, matchWrap());
        TextView subtitle = text("ثبت پرداخت‌ها، هزینه‌ها و گزارش ماهیانه", 13, false);
        root.addView(subtitle, matchWrap());

        LinearLayout navigation = horizontal();
        for (String item : new String[]{"خانه", "اعضا", "تراکنش‌ها", "گزارش"}) {
            Button button = button(item);
            button.setOnClickListener(v -> { page = item; renderPage(); });
            navigation.addView(button, new LinearLayout.LayoutParams(0, dp(48), 1));
        }
        root.addView(navigation, matchWrap());

        ScrollView scroll = new ScrollView(this);
        body = vertical();
        body.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        if ("خانه".equals(page)) renderDashboard();
        else if ("اعضا".equals(page)) renderMembers();
        else if ("تراکنش‌ها".equals(page)) renderTransactions();
        else renderReports();

        TextView footer = text("نسخه آفلاین ClassFund", 11, false);
        footer.setGravity(Gravity.CENTER);
        root.addView(footer, matchWrap());
        setContentView(root);
    }

    private void renderDashboard() {
        String currentMonth = db.month();
        long income = db.sum("INCOME", currentMonth);
        long expenses = db.sum("EXPENSE", currentMonth);
        card("خلاصه ماه جاری\n\nمجموع دریافتی: " + money(income) + "\nمجموع هزینه‌ها: " + money(expenses)
                + "\nمانده صندوق: " + money(income - expenses) + "\nماه: " + currentMonth);
        action("＋ ثبت پرداخت عضو", this::paymentDialog);
        action("－ ثبت هزینه کلاس", this::expenseDialog);
        action("مدیریت اعضا", () -> { page = "اعضا"; renderPage(); });
        action("مشاهده تراکنش‌ها", () -> { page = "تراکنش‌ها"; renderPage(); });
        action("گزارش‌ها و بدهی اعضا", () -> { page = "گزارش"; renderPage(); });
    }

    private void renderMembers() {
        action("＋ افزودن عضو جدید", () -> memberDialog(null, "", 0));
        try (Cursor cursor = db.members()) {
            if (cursor.getCount() == 0) card("هنوز عضوی ثبت نشده است.");
            while (cursor.moveToNext()) {
                long id = cursor.getLong(0);
                String name = cursor.getString(1);
                long fee = cursor.getLong(2);
                card(name + "\nحق عضویت ماهیانه: " + money(fee));
                action("ویرایش اطلاعات «" + name + "»", () -> memberDialog(id, name, fee));
                action("غیرفعال‌سازی «" + name + "»", () -> new AlertDialog.Builder(this)
                        .setMessage("این عضو غیرفعال شود؟ سوابق مالی او حذف نخواهد شد.")
                        .setNegativeButton("انصراف", null)
                        .setPositiveButton("غیرفعال‌سازی", (d, w) -> {
                            try { db.deactivate(id); renderPage(); }
                            catch (RuntimeException e) { showError("غیرفعال‌سازی عضو", e); }
                        }).show());
            }
        }
    }

    private void memberDialog(Long id, String oldName, long oldFee) {
        LinearLayout box = vertical(); box.setPadding(20, 4, 20, 4);
        EditText name = new EditText(this); name.setHint("نام و نام خانوادگی"); name.setText(oldName);
        EditText fee = amountInput("حق عضویت ماهیانه (تومان)"); if (oldFee > 0) fee.setText(String.valueOf(oldFee));
        box.addView(name, matchWrap()); box.addView(fee, matchWrap());
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(id == null ? "افزودن عضو" : "ویرایش عضو")
                .setView(box).setNegativeButton("انصراف", null).setPositiveButton("ذخیره", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String memberName = name.getText().toString().trim();
            Long monthlyFee = parseAmount(fee.getText().toString(), true);
            if (memberName.isEmpty() || monthlyFee == null) { toast("نام و مبلغ معتبر وارد کنید."); return; }
            try {
                if (id == null) db.addMember(memberName, monthlyFee);
                else db.updateMember(id, memberName, monthlyFee);
                dialog.dismiss(); renderPage(); toast("اطلاعات عضو ذخیره شد.");
            } catch (RuntimeException e) { showError("ذخیره عضو", e); }
        }));
        dialog.show();
    }

    private void paymentDialog() {
        ArrayList<Long> memberIds = new ArrayList<>();
        ArrayList<String> memberNames = new ArrayList<>();
        try (Cursor cursor = db.members()) {
            while (cursor.moveToNext()) { memberIds.add(cursor.getLong(0)); memberNames.add(cursor.getString(1)); }
        }
        if (memberIds.isEmpty()) { toast("ابتدا یک عضو فعال اضافه کنید."); return; }
        LinearLayout box = vertical(); box.setPadding(20, 4, 20, 4);
        Spinner members = new Spinner(this);
        members.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, memberNames));
        EditText amount = amountInput("مبلغ پرداختی (تومان)");
        EditText note = new EditText(this); note.setHint("شرح پرداخت (اختیاری)");
        box.addView(members, matchWrap()); box.addView(amount, matchWrap()); box.addView(note, matchWrap());
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("ثبت پرداخت عضو").setView(box)
                .setNegativeButton("انصراف", null).setPositiveButton("ثبت پرداخت", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            Long value = parseAmount(amount.getText().toString(), false);
            if (value == null) { toast("مبلغ باید عددی و بیشتر از صفر باشد."); return; }
            try {
                db.addTx("INCOME", memberIds.get(members.getSelectedItemPosition()), value, note.getText().toString());
                dialog.dismiss(); renderPage(); toast("پرداخت ثبت شد.");
            } catch (RuntimeException e) { showError("ثبت پرداخت", e); }
        }));
        dialog.show();
    }

    private void expenseDialog() {
        LinearLayout box = vertical(); box.setPadding(20, 4, 20, 4);
        EditText amount = amountInput("مبلغ هزینه (تومان)");
        EditText note = new EditText(this); note.setHint("شرح هزینه");
        box.addView(amount, matchWrap()); box.addView(note, matchWrap());
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("ثبت هزینه کلاس").setView(box)
                .setNegativeButton("انصراف", null).setPositiveButton("ثبت هزینه", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            Long value = parseAmount(amount.getText().toString(), false);
            if (value == null || note.getText().toString().trim().isEmpty()) { toast("مبلغ و شرح هزینه را وارد کنید."); return; }
            try {
                db.addTx("EXPENSE", null, value, note.getText().toString());
                dialog.dismiss(); renderPage(); toast("هزینه ثبت شد.");
            } catch (RuntimeException e) { showError("ثبت هزینه", e); }
        }));
        dialog.show();
    }

    private void renderTransactions() {
        try (Cursor cursor = db.transactions(db.month())) {
            if (cursor.getCount() == 0) card("در ماه جاری تراکنشی ثبت نشده است.");
            while (cursor.moveToNext()) {
                long id = cursor.getLong(0), amount = cursor.getLong(2), timestamp = cursor.getLong(4);
                String type = cursor.getString(1), note = cursor.getString(3), member = cursor.getString(5);
                String date = new SimpleDateFormat("yyyy/MM/dd  HH:mm", new Locale("fa", "IR")).format(new Date(timestamp));
                card(("INCOME".equals(type) ? "دریافت از عضو" : "هزینه کلاس") + "\nمبلغ: " + money(amount)
                        + "\nعنوان/عضو: " + safe(note) + " / " + safe(member) + "\nتاریخ: " + date);
                action("حذف این تراکنش", () -> new AlertDialog.Builder(this)
                        .setMessage("حذف تراکنش برگشت‌پذیر نیست. ادامه می‌دهید؟")
                        .setNegativeButton("انصراف", null)
                        .setPositiveButton("حذف تراکنش", (d, w) -> {
                            try { db.deleteTx(id); renderPage(); toast("تراکنش حذف شد."); }
                            catch (RuntimeException e) { showError("حذف تراکنش", e); }
                        }).show());
            }
        }
    }

    private void renderReports() {
        long income = db.sum("INCOME", null), expenses = db.sum("EXPENSE", null);
        card("گزارش کل دوره\n\nمجموع درآمد: " + money(income) + "\nمجموع هزینه: " + money(expenses)
                + "\nمانده صندوق: " + money(income - expenses));
        card("وضعیت پرداخت حق عضویت ماه جاری");
        try (Cursor cursor = db.membersWithPaid(db.month())) {
            if (cursor.getCount() == 0) card("عضو فعالی برای گزارش وجود ندارد.");
            while (cursor.moveToNext()) {
                String name = cursor.getString(1);
                long due = cursor.getLong(2), paid = cursor.getLong(3);
                long outstanding = Math.max(0L, due - paid);
                card(name + "\nحق عضویت: " + money(due) + "\nپرداخت‌شده: " + money(paid)
                        + "\nبدهی باقی‌مانده: " + money(outstanding)
                        + (paid >= due ? "\nوضعیت: تسویه‌شده" : "\nوضعیت: دارای بدهی"));
            }
        }
        action("خروجی فایل CSV تراکنش‌ها", this::exportCsv);
    }

    private void exportCsv() {
        StringBuilder csv = new StringBuilder("\uFEFFtype,amount_toman,description,created_at,member\r\n");
        try (Cursor cursor = db.transactions(null)) {
            while (cursor.moveToNext()) {
                csv.append(csvCell(cursor.getString(1))).append(',')
                        .append(cursor.getLong(2)).append(',')
                        .append(csvCell(cursor.getString(3))).append(',')
                        .append(cursor.getLong(4)).append(',')
                        .append(csvCell(cursor.getString(5))).append("\r\n");
            }
        }
        pendingCsv = csv.toString();
        createCsvDocument.launch("ClassFund-transactions-" + db.month() + ".csv");
    }

    private String csvCell(String value) {
        String clean = value == null ? "" : value;
        return "\"" + clean.replace("\"", "\"\"") + "\"";
    }

    private void writeCsvToUri(Uri uri) {
        if (uri == null) { toast("ذخیره فایل لغو شد."); return; }
        try (OutputStream output = getContentResolver().openOutputStream(uri, "wt")) {
            if (output == null) throw new IllegalStateException("امکان باز کردن فایل خروجی وجود ندارد.");
            output.write(pendingCsv.getBytes(StandardCharsets.UTF_8));
            output.flush();
            toast("فایل CSV ذخیره شد.");
        } catch (Exception e) {
            android.util.Log.e("ClassFundCSV", "CSV export failed", e);
            toast("ذخیره CSV ناموفق بود: " + safe(e.getMessage()));
        }
    }

    private EditText amountInput(String hint) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        return input;
    }

    private Long parseAmount(String raw, boolean allowZero) {
        if (raw == null) return null;
        String value = raw.trim().replace(",", "").replace("٬", "").replace(" ", "");
        StringBuilder ascii = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch >= '۰' && ch <= '۹') ch = (char) ('0' + ch - '۰');
            else if (ch >= '٠' && ch <= '٩') ch = (char) ('0' + ch - '٠');
            ascii.append(ch);
        }
        try {
            long amount = Long.parseLong(ascii.toString());
            return amount < 0 || (!allowZero && amount == 0) ? null : amount;
        } catch (NumberFormatException e) { return null; }
    }

    private String money(long amount) { return numberFormat.format(amount) + " تومان"; }
    private String safe(String value) { return value == null || value.trim().isEmpty() ? "—" : value; }
    private TextView text(String value, int size, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value); view.setTextSize(size); view.setTextColor(dark);
        view.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        view.setPadding(5, 9, 5, 9);
        if (bold) view.setTypeface(null, Typeface.BOLD);
        return view;
    }
    private LinearLayout vertical() { LinearLayout layout = new LinearLayout(this); layout.setOrientation(LinearLayout.VERTICAL); layout.setLayoutDirection(View.LAYOUT_DIRECTION_RTL); return layout; }
    private LinearLayout horizontal() { LinearLayout layout = new LinearLayout(this); layout.setOrientation(LinearLayout.HORIZONTAL); layout.setLayoutDirection(View.LAYOUT_DIRECTION_RTL); layout.setGravity(Gravity.CENTER_VERTICAL); return layout; }
    private LinearLayout.LayoutParams matchWrap() { return new LinearLayout.LayoutParams(-1, -2); }
    private int dp(int value) { return (int) (value * getResources().getDisplayMetrics().density + 0.5f); }
    private Button button(String label) {
        Button button = new Button(this); button.setText(label); button.setTextSize(12); button.setAllCaps(false); button.setTextColor(dark); return button;
    }
    private void card(String value) {
        TextView view = text(value, 15, true);
        view.setBackgroundColor(0xFFFFFFFF);
        view.setPadding(16, 15, 16, 15);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(0, dp(6), 0, dp(6));
        body.addView(view, params);
    }
    private void action(String label, Runnable callback) {
        Button button = button(label);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(0, dp(3), 0, dp(3));
        body.addView(button, params);
        button.setOnClickListener(v -> callback.run());
    }
    private void showError(String operation, Exception error) {
        android.util.Log.e("ClassFund", operation + " failed", error);
        new AlertDialog.Builder(this).setTitle("خطا")
                .setMessage(operation + " انجام نشد.\n" + safe(error.getMessage()))
                .setPositiveButton("متوجه شدم", null).show();
    }
    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
}

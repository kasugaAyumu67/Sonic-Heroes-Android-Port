package com.heroesrecomp.sonicheroes;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

/**
 * First screen of the app. It installs the game in three steps, each shown with a progress bar:
 * the player picks the disc, the disc is copied into the app's folder, and the native code converts
 * it (once). Then the game starts. Later launches go straight to the game.
 */
public class ImportActivity extends Activity {

    private static final int PICK_DISC = 1;
    private static final String[] IMAGE_EXTENSIONS = {".iso", ".rvz", ".wia", ".ciso", ".gcz", ".gcm", ".wbfs"};
    private static final int BUFFER_SIZE = 1 << 20;
    private static final long PROGRESS_STEP = 64L << 20;

    private native static boolean nativeExport(String dir);
    private native static int nativeExportPercent();
    private native static String nativeExportError();

    // The export runs at most once per process: the activity can be recreated (rotation, going back to
    // it) while the export is still running, and a second export into the same folder corrupts the copy.
    private static volatile boolean sExportRunning;

    private TextView status;
    private ProgressBar progress;
    private Button button;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private volatile boolean exporting;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setGameLanguage();
        File dir = filesDir();
        if (new File(dir, "game/sys/main.dol").exists()) {
            startGame();
            return;
        }
        buildUi();
        if (hasDiscImage(dir))
            startExport(dir);
    }

    // The game picks its language (and so its font and event files) from LANG, the same way the desktop
    // build reads the system language. Pass the phone's language to the native side before it starts.
    private void setGameLanguage() {
        try {
            Locale loc = Locale.getDefault();
            String country = loc.getCountry().isEmpty() ? "" : "_" + loc.getCountry();
            android.system.Os.setenv("LANG", loc.getLanguage() + country + ".UTF-8", true);
        } catch (Exception ignored) {
        }
    }

    private File filesDir() {
        File dir = getExternalFilesDir(null);
        return dir != null ? dir : getFilesDir();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.BLACK);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Sonic Heroes");
        title.setTextColor(Color.WHITE);
        title.setTextSize(28);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        status = new TextView(this);
        status.setText("Elige tu disco de Sonic Heroes (G9SE8P): ISO, RVZ, WIA, CISO, GCZ, GCM o WBFS.\n"
                + "El juego lo copiará a su carpeta y lo preparará la primera vez que se abra.");
        status.setTextColor(Color.LTGRAY);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, pad / 2, 0, pad / 2);
        root.addView(status);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setVisibility(View.GONE);
        root.addView(progress, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        button = new Button(this);
        button.setText("Elegir disco");
        button.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                pick.addCategory(Intent.CATEGORY_OPENABLE);
                pick.setType("*/*");
                startActivityForResult(pick, PICK_DISC);
            }
        });
        root.addView(button);

        setContentView(root);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != PICK_DISC)
            return;
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            status.setText("No se eligió ningún disco.");
            return;
        }
        importDisc(data.getData());
    }

    private void importDisc(final Uri uri) {
        button.setEnabled(false);
        progress.setVisibility(View.VISIBLE);
        progress.setIndeterminate(true);
        status.setText("Copiando disco...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                File partial = null;
                try {
                    String name = displayName(uri);
                    if (name == null || !isImageName(name))
                        throw new Exception("El archivo debe ser ISO, RVZ, WIA, CISO, GCZ, GCM o WBFS.");
                    final File dir = filesDir();
                    dir.mkdirs();
                    for (File old : dir.listFiles()) {
                        if (old.isFile() && isImageName(old.getName()))
                            old.delete();
                    }
                    partial = new File(dir, name + ".part");
                    File target = new File(dir, name);
                    copy(uri, partial);
                    if (!partial.renameTo(target))
                        throw new Exception("No se pudo guardar el disco en " + dir.getAbsolutePath());
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            startExport(dir);
                        }
                    });
                } catch (final Exception e) {
                    if (partial != null)
                        partial.delete();
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            showError(e.getMessage());
                        }
                    });
                }
            }
        }).start();
    }

    private void copy(Uri uri, File dst) throws Exception {
        long total = sizeOf(uri);
        long done = 0;
        long nextReport = PROGRESS_STEP;
        long lastPercent = -1;
        byte[] buf = new byte[BUFFER_SIZE];
        try (InputStream in = getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(dst)) {
            if (in == null)
                throw new Exception("No se pudo abrir el archivo elegido.");
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                done += n;
                if (total > 0 && done * 100 / total != lastPercent) {
                    lastPercent = done * 100 / total;
                    progressAsync(lastPercent, String.format(Locale.US, "Copiando disco... %d%%", lastPercent));
                }
                if (done >= nextReport) {
                    nextReport += PROGRESS_STEP;
                    final String text = String.format(Locale.US, "Copiando disco... %d MB", done >> 20);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            status.setText(text);
                        }
                    });
                }
            }
        }
    }

    private void progressAsync(final long percent, final String text) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                progress.setIndeterminate(false);
                progress.setProgress((int) percent);
                status.setText(text);
            }
        });
    }

    // Converts the disc in the native code, polling its progress for the bar.
    private void startExport(final File dir) {
        if (sExportRunning)
            return;
        sExportRunning = true;
        button.setVisibility(View.GONE);
        progress.setVisibility(View.VISIBLE);
        progress.setIndeterminate(false);
        progress.setProgress(0);
        status.setText("Preparando el juego (solo la primera vez)...");
        try {
            System.loadLibrary("main");
        } catch (UnsatisfiedLinkError e) {
            sExportRunning = false;
            showError("No se pudo cargar el motor del juego: " + e.getMessage());
            return;
        }
        exporting = true;
        handler.post(new Runnable() {
            @Override
            public void run() {
                if (!exporting)
                    return;
                int p = nativeExportPercent();
                progress.setProgress(p);
                status.setText(String.format(Locale.US, "Preparando el juego (solo la primera vez)... %d%%", p));
                handler.postDelayed(this, 500);
            }
        });
        new Thread(new Runnable() {
            @Override
            public void run() {
                final boolean ok = nativeExport(dir.getAbsolutePath());
                final String error = ok ? null : nativeExportError();
                sExportRunning = false;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        exporting = false;
                        if (ok)
                            startGame();
                        else
                            showError(error);
                    }
                });
            }
        }).start();
    }

    private void showError(String message) {
        exporting = false;
        progress.setVisibility(View.GONE);
        status.setText("Error: " + message);
        button.setVisibility(View.VISIBLE);
        button.setEnabled(true);
    }

    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int col = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (col >= 0)
                    return c.getString(col);
            }
        } catch (Exception ignored) {
        }
        return uri.getLastPathSegment();
    }

    private long sizeOf(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int col = c.getColumnIndex(OpenableColumns.SIZE);
                if (col >= 0 && !c.isNull(col))
                    return c.getLong(col);
            }
        } catch (Exception ignored) {
        }
        return -1;
    }

    private void startGame() {
        startActivity(new Intent(this, org.libsdl.app.SDLActivity.class));
        finish();
    }

    private static boolean hasDiscImage(File dir) {
        File[] files = dir.listFiles();
        if (files == null)
            return false;
        for (File f : files)
            if (f.isFile() && isImageName(f.getName()))
                return true;
        return false;
    }

    private static boolean isImageName(String name) {
        String lower = name.toLowerCase(Locale.US);
        for (String ext : IMAGE_EXTENSIONS)
            if (lower.endsWith(ext))
                return true;
        return false;
    }
}

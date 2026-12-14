package com.heroesrecomp.sonicheroes;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

/**
 * First screen of the app. When the game isn't installed yet and no disc image is in the
 * app's folder, it asks for the player's Sonic Heroes disc and copies it there. Then it starts
 * the game, which exports the disc on its first run.
 */
public class ImportActivity extends Activity {

    private static final int PICK_DISC = 1;
    private static final String[] IMAGE_EXTENSIONS = {".iso", ".rvz", ".wia", ".ciso", ".gcz", ".gcm", ".wbfs"};
    private static final int BUFFER_SIZE = 1 << 20;
    private static final long PROGRESS_STEP = 64L << 20;

    private TextView status;
    private Button button;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        File dir = filesDir();
        if (new File(dir, "game/sys/main.dol").exists() || hasDiscImage(dir)) {
            startGame();
            return;
        }
        buildUi();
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
        status.setText("Copiando disco...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                File partial = null;
                try {
                    String name = displayName(uri);
                    if (name == null || !isImageName(name))
                        throw new Exception("El archivo debe ser ISO, RVZ, WIA, CISO, GCZ, GCM o WBFS.");
                    File dir = filesDir();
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
                            startGame();
                        }
                    });
                } catch (final Exception e) {
                    if (partial != null)
                        partial.delete();
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            status.setText("Error: " + e.getMessage());
                            button.setEnabled(true);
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
        byte[] buf = new byte[BUFFER_SIZE];
        try (InputStream in = getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(dst)) {
            if (in == null)
                throw new Exception("No se pudo abrir el archivo elegido.");
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                done += n;
                if (done >= nextReport) {
                    nextReport += PROGRESS_STEP;
                    final String text = total > 0
                            ? String.format(Locale.US, "Copiando disco... %d%%", done * 100 / total)
                            : String.format(Locale.US, "Copiando disco... %d MB", done >> 20);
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
